package microservices.idempotentconsumer;

import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.LongSupplier;

/**
 * Processes each message id at most once (within a retention window), turning at-least-once
 * delivery into effectively-once processing.
 *
 * <p>The processed id is recorded in the same commit as the handler's writes. Record it first and
 * a failing effect is lost (see {@link RecordFirstConsumer}); record it in a separate step after
 * and a crash in between processes the message twice.
 *
 * <p>Memory is bounded: an id is forgotten {@code retentionMs} after it was processed (injected
 * clock). A duplicate arriving later than that is processed again, so the window must be longer
 * than the broker's longest redelivery delay.
 *
 * @author Animesh Kumar Dubey
 */
public final class IdempotentMessageConsumer {

    private final MessageHandler handler;
    private final LongSupplier clock;
    private final long retentionMs;
    private final Map<String, Long> state = new HashMap<>(); // the consumer's own data
    // id -> processed-at, in processing order. Times only grow, so expiry can stop at the first
    // entry that is still fresh.
    private final LinkedHashMap<String, Long> processed = new LinkedHashMap<>();
    private int duplicates;

    /**
     * Creates the consumer.
     *
     * @param handler the side effect
     * @param clock current time in milliseconds
     * @param retentionMs how long processed ids are remembered, at least 1
     * @throws IllegalArgumentException if {@code retentionMs} is not positive
     */
    public IdempotentMessageConsumer(MessageHandler handler, LongSupplier clock, long retentionMs) {
        if (retentionMs <= 0) {
            throw new IllegalArgumentException("retentionMs must be positive");
        }
        this.handler = handler;
        this.clock = clock;
        this.retentionMs = retentionMs;
    }

    /**
     * Processes a message unless its id is remembered. If the handler throws, none of its writes
     * are kept, the id is not recorded and the exception propagates, so a redelivery tries again.
     *
     * @param message the message
     * @return true if processed now, false if skipped as a duplicate
     */
    public synchronized boolean handle(Message message) {
        forgetExpired();
        if (processed.containsKey(message.messageId())) {
            duplicates++;
            return false;
        }
        ConsumerTransaction tx = new ConsumerTransaction(state);
        handler.handle(message, tx);
        // Commit: effect and id in one step (one database transaction in a real service).
        state.putAll(tx.writes());
        processed.put(message.messageId(), clock.getAsLong());
        return true;
    }

    /**
     * Committed value of a key.
     *
     * @param key key
     * @return the value, 0 if absent
     */
    public synchronized long value(String key) {
        return state.getOrDefault(key, 0L);
    }

    /**
     * How many ids are remembered right now, after forgetting expired ones.
     *
     * @return remembered ids
     */
    public synchronized int remembered() {
        forgetExpired();
        return processed.size();
    }

    /**
     * How many duplicate deliveries were skipped.
     *
     * @return duplicate count
     */
    public synchronized int duplicates() {
        return duplicates;
    }

    private void forgetExpired() {
        long now = clock.getAsLong();
        Iterator<Map.Entry<String, Long>> it = processed.entrySet().iterator();
        while (it.hasNext() && now - it.next().getValue() >= retentionMs) {
            it.remove();
        }
    }
}
