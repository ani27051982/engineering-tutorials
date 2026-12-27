package com.tutorials.changelog.cache;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

/**
 * One cache server: an LRU map with a TTL that also remembers, per key, the newest delete it
 * has seen.
 *
 * <p><b>The rule.</b> A fill carries the commit version it was read at. A delete carries the
 * commit version of its change. A fill is refused when its version is lower than the newest
 * delete of that key. A delete removes the entry only when the entry was read before that
 * version. So the order in which fills, deletes and repeats arrive does not matter.
 *
 * <p><b>Where deletes are remembered.</b> A key without an entry keeps a <i>tombstone</i>; a key
 * with an entry keeps the version inside the entry. Both must go at some time, and forgetting one
 * must not open the door for an old fill. So the node keeps one more number, the <i>floor</i>:
 * the highest delete version it has forgotten. A fill for a key without an entry must be at
 * least that new.
 *
 * <p><b>Reachable and open.</b> A node that was cut off may have missed deletes, so after the
 * cut it does not serve (it is not <i>open</i>) until the invalidator has caught it up.
 *
 * @author Animesh Kumar Dubey
 */
public final class CacheNode {

    /**
     * Settings of a node.
     *
     * @param capacity           entries before the least recently used one goes
     * @param maxTombstones      tombstones before the oldest one goes
     * @param ttlMicros          life of an entry
     * @param tombstoneTtlMicros life of a tombstone
     * @param versioned          false turns the version rule off, to show what breaks
     * @param gated              false lets a node serve at once after a cut, to show what breaks
     */
    public record Config(int capacity, int maxTombstones, long ttlMicros, long tombstoneTtlMicros,
                         boolean versioned, boolean gated) {

        /** @return 10,000 entries and tombstones, TTL 10 minutes, tombstones 10 s, all rules on */
        public static Config standard() {
            return new Config(10_000, 10_000, 600_000_000, 10_000_000, true, true);
        }

        /** @return the same with the version rule off */
        public Config withoutVersions() {
            return new Config(capacity, maxTombstones, ttlMicros, tombstoneTtlMicros, false, gated);
        }

        /** @return the same without the gate after a cut */
        public Config withoutGate() {
            return new Config(capacity, maxTombstones, ttlMicros, tombstoneTtlMicros, versioned, false);
        }
    }

    /** What a delete did. */
    public enum DeleteResult {
        /** An older entry was removed. */
        REMOVED,
        /** The entry already contained the change; it stays. */
        KEPT_NEWER,
        /** There was no entry; only the version was remembered. */
        NOT_CACHED
    }

    /**
     * A cached value.
     *
     * @param value      the value
     * @param version    commit version it was read at
     * @param lastDelete newest delete seen for the key while this entry was there
     * @param expiresAt  end of its TTL
     */
    public record Entry(String value, long version, long lastDelete, long expiresAt) {
    }

    private record Tombstone(long version, long expiresAt) {
    }

    /**
     * Counters since the node was created.
     *
     * @param hits          reads answered
     * @param misses        reads with no entry
     * @param fills         fills accepted
     * @param refusedFills  fills refused because a newer delete or value was known
     * @param removed       deletes that removed an entry
     * @param keptNewer     deletes that found an entry already containing the change
     * @param notCached     deletes for keys without an entry
     */
    public record Stats(long hits, long misses, long fills, long refusedFills, long removed, long keptNewer,
                        long notCached) {

        /** @return all deletes applied */
        public long deletes() {
            return removed + keptNewer + notCached;
        }
    }

    private final String id;
    private final Config config;
    /** Access order, so the first entry is the least recently used. */
    private final LinkedHashMap<String, Entry> entries = new LinkedHashMap<>(64, 0.75f, true);
    /** Insertion order, which is also expiry order because every tombstone has the same TTL. */
    private final LinkedHashMap<String, Tombstone> tombstones = new LinkedHashMap<>();
    private long floor;
    private boolean reachable = true;
    private boolean open = true;
    private long returns;
    private long hits;
    private long misses;
    private long fills;
    private long refusedFills;
    private final long[] deletes = new long[DeleteResult.values().length];

    /**
     * Creates an empty, open node.
     *
     * @param id     node name
     * @param config its settings
     */
    public CacheNode(String id, Config config) {
        this.id = id;
        this.config = config;
    }

    /** @return the node name */
    public String id() {
        return id;
    }

    /**
     * Reads a key.
     *
     * @param key the key
     * @param now current time
     * @return the entry, or null on a miss
     * @throws CacheUnavailableException if the node is cut off or not open
     */
    public synchronized Entry get(String key, long now) {
        requireServing();
        Entry e = entries.get(key);
        if (e != null && e.expiresAt() <= now) {
            forget(key);
            e = null;
        }
        if (e == null) {
            misses++;
        } else {
            hits++;
        }
        return e;
    }

    /**
     * Offers a value that was read from the database.
     *
     * @param key     the key
     * @param value   the value
     * @param version commit version it was read at
     * @param now     current time
     * @return false when the node knows that the value is old
     * @throws CacheUnavailableException if the node is cut off or not open
     */
    public synchronized boolean fill(String key, String value, long version, long now) {
        requireServing();
        dropOldTombstones(now);
        Entry old = entries.get(key);
        Tombstone tomb = tombstones.get(key);
        long lastDelete = old != null ? old.lastDelete() : tomb != null ? tomb.version() : 0;
        if (config.versioned()) {
            // The floor counts even when there is a tombstone: a late, old delete can make a tombstone
            // that knows less about the key than the floor does.
            long needed = old != null ? old.version() : Math.max(floor, tomb != null ? tomb.version() : 0);
            if (version < needed) {
                refusedFills++;
                return false;
            }
        }
        tombstones.remove(key);
        entries.put(key, new Entry(value, version, lastDelete, now + config.ttlMicros()));
        if (entries.size() > config.capacity()) {
            forget(entries.keySet().iterator().next());
        }
        fills++;
        return true;
    }

    /**
     * Applies one invalidation. Safe to repeat and safe in any order.
     *
     * @param delete key and version
     * @param now    current time
     * @return what it did
     * @throws CacheUnavailableException if the node is cut off
     */
    public synchronized DeleteResult delete(Delete delete, long now) {
        requireReachable();
        DeleteResult result = apply(delete, now);
        deletes[result.ordinal()]++;
        return result;
    }

    private DeleteResult apply(Delete delete, long now) {
        String key = delete.key();
        Entry e = entries.get(key);
        if (!config.versioned()) {
            return entries.remove(key) == null ? DeleteResult.NOT_CACHED : DeleteResult.REMOVED;
        }
        if (e != null && e.version() >= delete.version()) {
            entries.put(key, new Entry(e.value(), e.version(), Math.max(e.lastDelete(), delete.version()),
                    e.expiresAt()));
            return DeleteResult.KEPT_NEWER;
        }
        entries.remove(key);
        // Remove first: a new insertion puts the key at the end, where its new expiry belongs.
        Tombstone old = tombstones.remove(key);
        long version = Math.max(delete.version(), old == null ? 0 : old.version());
        tombstones.put(key, new Tombstone(version, now + config.tombstoneTtlMicros()));
        dropOldTombstones(now);
        return e == null ? DeleteResult.NOT_CACHED : DeleteResult.REMOVED;
    }

    /**
     * Removes every entry that was read before a version. The invalidator uses this when it no
     * longer knows which keys the node missed.
     *
     * @param version entries read at this version or later stay
     * @return how many entries went
     * @throws CacheUnavailableException if the node is cut off
     */
    public synchronized int flushOlderThan(long version) {
        requireReachable();
        int before = entries.size();
        entries.values().removeIf(e -> e.version() < version);
        floor = Math.max(floor, version);
        return before - entries.size();
    }

    /** The network loses the node. Its memory stays as it is. */
    public synchronized void cut() {
        reachable = false;
    }

    /** The network finds the node again. It waits for {@link #open} before it serves. */
    public synchronized void heal() {
        reachable = true;
        returns++;
        open = !config.gated();
    }

    /** The process restarts with empty memory. It has also forgotten every delete it had seen. */
    public synchronized void restart() {
        entries.clear();
        tombstones.clear();
        floor = 0;
        heal();
    }

    /**
     * The invalidator says that the node has every delete up to a version, so it may serve.
     *
     * @param version fills for keys without an entry must be at least this new
     */
    public synchronized void open(long version) {
        requireReachable();
        floor = Math.max(floor, version);
        open = true;
    }

    /** @return true unless the node is cut off */
    public synchronized boolean isReachable() {
        return reachable;
    }

    /** @return true when the node may serve reads and fills */
    public synchronized boolean isOpen() {
        return open;
    }

    /** @return how often the node came back after a cut or a restart */
    public synchronized long returns() {
        return returns;
    }

    /** @return a copy of the entries, sorted by key (expired ones included) */
    public synchronized Map<String, Entry> entries() {
        return new TreeMap<>(entries);
    }

    /** @return tombstones held */
    public synchronized int tombstones() {
        return tombstones.size();
    }

    /** @return the highest delete version the node has forgotten */
    public synchronized long floor() {
        return floor;
    }

    /** @return the counters */
    public synchronized Stats stats() {
        return new Stats(hits, misses, fills, refusedFills, deletes[DeleteResult.REMOVED.ordinal()],
                deletes[DeleteResult.KEPT_NEWER.ordinal()], deletes[DeleteResult.NOT_CACHED.ordinal()]);
    }

    /** Drops an entry but not the knowledge that its key was deleted at some version. */
    private void forget(String key) {
        floor = Math.max(floor, entries.remove(key).lastDelete());
    }

    private void dropOldTombstones(long now) {
        Iterator<Tombstone> oldest = tombstones.values().iterator();
        while (oldest.hasNext()) {
            Tombstone t = oldest.next();
            if (t.expiresAt() > now && tombstones.size() <= config.maxTombstones()) {
                return;
            }
            floor = Math.max(floor, t.version());
            oldest.remove();
        }
    }

    private void requireReachable() {
        if (!reachable) {
            throw new CacheUnavailableException(id + " does not answer");
        }
    }

    private void requireServing() {
        requireReachable();
        if (!open) {
            throw new CacheUnavailableException(id + " is catching up on deletes");
        }
    }
}
