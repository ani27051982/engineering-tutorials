package microservices.idempotentconsumer;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * DO NOT COPY: records the message id <em>before</em> the side effect.
 *
 * <p>If the handler fails after the id was recorded, the broker redelivers the message, this
 * consumer sees a known id and skips it: the effect is lost for good. Kept so the tests can show
 * the bug next to {@link IdempotentMessageConsumer}.
 *
 * @author Animesh Kumar Dubey
 */
public final class RecordFirstConsumer {

    private final MessageHandler handler;
    private final Map<String, Long> state = new HashMap<>();
    private final Set<String> processed = new HashSet<>();

    /**
     * Creates the consumer.
     *
     * @param handler the side effect
     */
    public RecordFirstConsumer(MessageHandler handler) {
        this.handler = handler;
    }

    /**
     * Records the id, then runs the handler (the wrong order).
     *
     * @param message the message
     * @return true if the handler ran, false if the id was known
     */
    public boolean handle(Message message) {
        if (!processed.add(message.messageId())) { // BUG: recorded before the effect succeeded
            return false;
        }
        ConsumerTransaction tx = new ConsumerTransaction(state);
        handler.handle(message, tx);
        state.putAll(tx.writes());
        return true;
    }

    /**
     * Committed value of a key.
     *
     * @param key key
     * @return the value, 0 if absent
     */
    public long value(String key) {
        return state.getOrDefault(key, 0L);
    }
}
