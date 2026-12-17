package microservices.idempotentconsumer;

import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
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

    /**
     * Runnable demo of the Idempotent Consumer lesson on a fake clock: a redelivered message id is
     * recognised and skipped, a failing handler records neither the effect nor the id (so the
     * retry still works), and ids are forgotten after the retention window. The record-first
     * variant shows the bug this ordering prevents: a failure after recording the id loses the
     * effect for good.
     *
     * <p>Run from {@code designpatterns/java}:
     * {@code make run CLASS=microservices.idempotentconsumer.IdempotentMessageConsumer}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Idempotent Consumer ==");
        AtomicLong now = new AtomicLong();
        boolean[] failNext = {false};
        MessageHandler credit = (m, tx) -> {
            String[] p = m.body().split(":");
            tx.put(p[0], tx.get(p[0]) + Long.parseLong(p[1]));
            if (failNext[0]) {
                failNext[0] = false;
                throw new IllegalStateException("handler crashed after writing");
            }
        };
        IdempotentMessageConsumer billing = new IdempotentMessageConsumer(credit, now::get, 60_000);
        System.out.println("handle(m1 acct-1:500) -> " + billing.handle(new Message("m1", "acct-1:500")));
        System.out.println("handle(m1) redelivered -> " + billing.handle(new Message("m1", "acct-1:500"))
                + ", balance " + billing.value("acct-1") + ", duplicates " + billing.duplicates());
        failNext[0] = true;
        try {
            billing.handle(new Message("m2", "acct-1:300"));
        } catch (IllegalStateException e) {
            // The id and the effect commit together, so a failure rolls back both.
            System.out.println("handle(m2) fails -> error: " + e.getMessage() + ", balance " + billing.value("acct-1"));
        }
        System.out.println("handle(m2) retried -> " + billing.handle(new Message("m2", "acct-1:300"))
                + ", balance " + billing.value("acct-1"));
        now.set(60_000);
        System.out.println("t=60000 (retention 60000) -> remembered ids " + billing.remembered()
                + "; an m1 arriving now would be applied again");

        RecordFirstConsumer buggy = new RecordFirstConsumer(credit);
        failNext[0] = true;
        try {
            buggy.handle(new Message("m3", "acct-2:700"));
        } catch (IllegalStateException e) {
            System.out.println("record-first handle(m3) fails -> error: " + e.getMessage());
        }
        System.out.println("record-first handle(m3) retried -> " + buggy.handle(new Message("m3", "acct-2:700"))
                + ", balance " + buggy.value("acct-2") + " (the credit is lost)");
    }
}
