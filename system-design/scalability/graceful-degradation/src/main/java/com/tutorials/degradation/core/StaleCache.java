package com.tutorials.degradation.core;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The last known good value per key, kept for fallbacks: every successful call stores its
 * answer with the time its call was sent, and a fallback serves it only while its age is
 * within the dependency's staleness bound. Bounded LRU: hot SKUs stay, cold ones fall out,
 * so the cache covers most requests but only a minority of SKUs.
 *
 * @author Animesh Kumar Dubey
 */
public final class StaleCache {

    /**
     * One cached value.
     *
     * @param value          the value
     * @param producedMicros when the call that fetched it was sent (not when its answer arrived,
     *                       and not when it was last read)
     */
    public record Entry(Object value, long producedMicros) {

        /**
         * @param nowMicros current time
         * @return age in microseconds
         */
        public long age(long nowMicros) {
            return Math.max(0, nowMicros - producedMicros);
        }
    }

    private final int capacity;
    private final LinkedHashMap<String, Entry> map;
    private long hits;
    private long misses;
    private long tooOld;

    /**
     * @param capacity maximum entries
     */
    public StaleCache(int capacity) {
        this.capacity = capacity;
        this.map = new LinkedHashMap<>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, Entry> eldest) {
                return size() > StaleCache.this.capacity;
            }
        };
    }

    /**
     * Stores a value unless a newer one is already there (late answers must not overwrite
     * fresher data).
     *
     * @param key            cache key
     * @param value          value
     * @param producedMicros when the call that fetched it was sent
     */
    public synchronized void put(String key, Object value, long producedMicros) {
        Entry old = map.get(key);
        if (old == null || old.producedMicros() <= producedMicros) {
            map.put(key, new Entry(value, producedMicros));
        }
    }

    /**
     * Looks up a value for a fallback.
     *
     * @param key         cache key
     * @param nowMicros   current time
     * @param boundMicros staleness bound
     * @return the entry if present and within the bound, else null
     */
    public synchronized Entry get(String key, long nowMicros, long boundMicros) {
        Entry e = map.get(key);
        if (e == null) {
            misses++;
            return null;
        }
        if (e.age(nowMicros) > boundMicros) {
            tooOld++;
            return null;
        }
        hits++;
        return e;
    }

    /**
     * @param key cache key
     * @return the entry regardless of age, or null
     */
    public synchronized Entry peek(String key) {
        return map.get(key);
    }

    /** @return entries held */
    public synchronized int size() {
        return map.size();
    }

    /** @return lookups served */
    public synchronized long hits() {
        return hits;
    }

    /** @return lookups with no entry */
    public synchronized long misses() {
        return misses;
    }

    /** @return lookups whose entry was older than the bound */
    public synchronized long tooOld() {
        return tooOld;
    }
}
