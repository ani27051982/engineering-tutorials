package microservices.idempotentconsumer;

import java.util.HashMap;
import java.util.Map;

/**
 * Writes staged by a handler. They become visible only when the consumer commits them, together
 * with the processed message id.
 *
 * @author Animesh Kumar Dubey
 */
public final class ConsumerTransaction {

    private final Map<String, Long> committed;
    private final Map<String, Long> writes = new HashMap<>();

    ConsumerTransaction(Map<String, Long> committed) {
        this.committed = committed;
    }

    /**
     * Reads a value as this transaction sees it (its own writes first).
     *
     * @param key key
     * @return the value, 0 if absent
     */
    public long get(String key) {
        Long staged = writes.get(key);
        return staged != null ? staged : committed.getOrDefault(key, 0L);
    }

    /**
     * Stages a write.
     *
     * @param key key
     * @param value new value
     */
    public void put(String key, long value) {
        writes.put(key, value);
    }

    Map<String, Long> writes() {
        return writes;
    }
}
