package com.tutorials.writepolicies.cache;

import com.tutorials.writepolicies.db.Row;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Predicate;

/**
 * One cache server (think one memcached or Redis process): a bounded LRU of versioned
 * entries with TTLs, plus the extras the write policies need.
 *
 * <ul>
 *   <li><b>Versioned sets.</b> {@link #setIfNewer} refuses a value older than what the
 *       node holds, and {@link #invalidate} leaves a <i>tombstone</i> carrying the
 *       writer's version, so a slow reader cannot put an old value back after a write
 *       (the compare-and-set fix of the cache-aside race).</li>
 *   <li><b>Leases</b> (as in Facebook's memcache paper): a miss hands out a token,
 *       {@link #delete} cancels it, and {@link #setWithLease} succeeds only with a token
 *       that is still valid. While one lease is out, other readers of the key are told to
 *       wait instead of all hitting the database (thundering-herd protection).</li>
 *   <li><b>Single-flight loads</b> for read-through: {@link #tryStartLoad}.</li>
 *   <li><b>Write-back buffer</b>: dirty records keyed by item, so a second write to a
 *       dirty key replaces the first (coalescing); flushed in batches; at most one flush in
 *       flight per key when ordered; an evicted dirty entry is flushed first, not
 *       dropped.</li>
 *   <li><b>Replica copies</b> of another node's dirty records, and a
 *       {@link WriteAheadLog} that survives {@link #crash()}.</li>
 * </ul>
 * Every method is atomic (synchronized). Races happen <i>between</i> calls, exactly as
 * they do between network round trips to a real cache.
 *
 * @author Animesh Kumar Dubey
 */
public final class CacheNode {

    /**
     * A cached value, or a tombstone left by an invalidation.
     *
     * @param value     the value (null for a tombstone or an absent item)
     * @param version   version of the write that produced it
     * @param storedAt  when it was stored, in microseconds
     * @param expiresAt when it expires
     * @param tombstone true for an invalidation marker (reads treat it as a miss)
     */
    public record Entry(String value, long version, long storedAt, long expiresAt, boolean tombstone) {
    }

    /** Outcome of {@link #getOrLease}. */
    public sealed interface LeaseResult {
        /** @param entry the cached entry */
        record Hit(Entry entry) implements LeaseResult {
        }

        /** @param token the lease to present to {@link #setWithLease} */
        record Granted(long token) implements LeaseResult {
        }

        /** Another reader holds the lease: wait a little and ask again. */
        record Wait() implements LeaseResult {
        }
    }

    /** A write-back record waiting for the database. */
    static final class Dirty {
        String value;
        long version;
        final long firstDirtyAt;
        int writes = 1;
        boolean urgent;
        long notBefore;

        Dirty(String value, long version, long firstDirtyAt) {
            this.value = value;
            this.version = version;
            this.firstDirtyAt = firstDirtyAt;
        }
    }

    private record Replica(String primary, Row row) {
    }

    private record Lease(long token, long expiresAt) {
    }

    private final String id;
    private final int capacity;
    private final LinkedHashMap<String, Entry> entries = new LinkedHashMap<>(16, 0.75f, true);
    private final Map<String, Lease> leases = new HashMap<>();
    private final Map<String, Long> loads = new HashMap<>();
    private final LinkedHashMap<String, Dirty> dirty = new LinkedHashMap<>();
    /** Rows on their way to the database, by key (one per key when flushes are ordered). */
    private final Map<String, List<Row>> inFlight = new HashMap<>();
    private final LinkedHashMap<String, Replica> replicas = new LinkedHashMap<>();
    private final WriteAheadLog wal = new WriteAheadLog();
    private boolean flushOnEviction = true;
    private boolean up = true;
    private int failNext;
    private long leaseSeq;
    private long restarts;

    private long hits;
    private long misses;
    private long sets;
    private long staleSetsRejected;
    private long evictions;
    private long dirtyEvictions;
    private long dirtyDropped;
    private long coalesced;
    private long crashes;

    /**
     * Creates a node.
     *
     * @param id       node id, for example {@code cache-1}
     * @param capacity most entries (values and tombstones) held at once
     */
    public CacheNode(String id, int capacity) {
        if (capacity < 1) {
            throw new IllegalArgumentException("capacity must be >= 1");
        }
        this.id = id;
        this.capacity = capacity;
    }

    /** @return the node id */
    public String id() {
        return id;
    }

    // ------------------------------------------------------------ availability

    private void check() {
        if (!up) {
            throw new CacheUnavailableException(id + " is down");
        }
        if (failNext > 0) {
            failNext--;
            throw new CacheUnavailableException(id + " timed out");
        }
    }

    /** @return true unless crashed or paused */
    public synchronized boolean isUp() {
        return up;
    }

    /**
     * The next {@code n} calls time out while the node keeps its data (a transient network
     * problem): the write-through "database ok, cache failed" case.
     *
     * @param n calls to fail
     */
    public synchronized void failNext(int n) {
        failNext = n;
    }

    /**
     * The process dies: memory (entries, leases, dirty buffer, replica copies) is lost;
     * the write-ahead log on disk is kept.
     *
     * @return dirty records that were in memory (lost unless logged, replicated or already
     *         on their way to the database)
     */
    public synchronized int crash() {
        int dirtyRecords = dirtyCount();
        up = false;
        crashes++;
        entries.clear();
        leases.clear();
        loads.clear();
        dirty.clear();
        inFlight.clear();
        replicas.clear();
        return dirtyRecords;
    }

    /** The node stops answering but keeps its memory (a partition or a long pause). */
    public synchronized void pause() {
        up = false;
    }

    /**
     * Answers again (after a restart or a pause).
     *
     * @param keepEntries false: drop entries, leases and dirty records first (the safe rejoin;
     *                    the caller has written the {@link #unflushed} rows to the database);
     *                    true: serve what it held before, which may have missed invalidations
     */
    public synchronized void resume(boolean keepEntries) {
        if (!keepEntries) {
            entries.clear();
            leases.clear();
            loads.clear();
            dirty.clear();
            inFlight.clear();
        }
        restarts++;
        up = true;
    }

    /**
     * How often the node came back. A slow fill that began before a restart must not land
     * after it: the tombstone or lease that would have refused it is gone.
     *
     * @return the number of {@link #resume} calls
     */
    public synchronized long restarts() {
        return restarts;
    }

    // ------------------------------------------------------------------ reads

    /**
     * Reads a live value.
     *
     * @param key item id
     * @param now current time
     * @return the entry, or null on a miss (absent, expired or a tombstone)
     */
    public synchronized Entry get(String key, long now) {
        check();
        Entry e = live(key, now);
        if (e == null || e.tombstone()) {
            misses++;
            return null;
        }
        hits++;
        return e;
    }

    /**
     * Write-back read: the cached entry, or the dirty record when the entry was evicted or
     * expired before its flush (the dirty buffer always has the newest acknowledged value).
     * A record whose flush is on its way still answers: until the commit, a miss would load
     * (and cache) the older row.
     *
     * @param key item id
     * @param now current time
     * @return the entry or null
     */
    public synchronized Entry getIncludingDirty(String key, long now) {
        check();
        Entry e = live(key, now);
        Row r = newestUnflushed(key);
        if (r != null && (e == null || e.version() < r.version())) {
            hits++;
            return new Entry(r.value(), r.version(), now, Long.MAX_VALUE, false);
        }
        if (e == null || e.tombstone()) {
            misses++;
            return null;
        }
        hits++;
        return e;
    }

    /** The newest version of a key the database may not have yet: dirty or being flushed. */
    private Row newestUnflushed(String key) {
        Dirty d = dirty.get(key);
        Row newest = d == null ? null : new Row(key, d.value, d.version);
        for (Row r : inFlight.getOrDefault(key, List.of())) {
            if (newest == null || r.version() > newest.version()) {
                newest = r;
            }
        }
        return newest;
    }

    private Entry live(String key, long now) {
        Entry e = entries.get(key);
        if (e != null && now >= e.expiresAt()) {
            entries.remove(key);
            return null;
        }
        return e;
    }

    // ------------------------------------------------------------------ writes

    /**
     * Stores a value whatever the node holds (the naive cache-aside set).
     *
     * @param key     item id
     * @param value   value
     * @param version its version
     * @param ttl     time to live in microseconds
     * @param now     current time
     */
    public synchronized void set(String key, String value, long version, long ttl, long now) {
        check();
        put(key, new Entry(value, version, now, now + ttl, false));
    }

    /**
     * Stores a value only if it is not older than what the node holds (value, tombstone or
     * unflushed write-back record): compare-and-set on the version.
     *
     * @param key     item id
     * @param value   value
     * @param version its version
     * @param ttl     time to live
     * @param now     current time
     * @return false if the node holds something newer (the set is refused)
     */
    public synchronized boolean setIfNewer(String key, String value, long version, long ttl, long now) {
        check();
        Entry old = live(key, now);
        Row unflushed = newestUnflushed(key);
        if ((old != null && old.version() > version) || (unflushed != null && unflushed.version() > version)) {
            staleSetsRejected++;
            return false;
        }
        put(key, new Entry(value, version, now, now + ttl, false));
        return true;
    }

    /**
     * Removes a key and cancels any lease on it (cache-aside delete-after-write).
     *
     * @param key item id
     */
    public synchronized void delete(String key) {
        check();
        entries.remove(key);
        leases.remove(key);
    }

    /**
     * Replaces the key with a tombstone that carries the writer's version, unless the node
     * already holds something newer. Also cancels a lease, and drops a dirty write-back
     * record and its log record, which the database has now overtaken.
     *
     * @param key          item id
     * @param version      the write's version
     * @param tombstoneTtl how long the tombstone guards the key
     * @param now          current time
     */
    public synchronized void invalidate(String key, long version, long tombstoneTtl, long now) {
        check();
        leases.remove(key);
        Dirty d = dirty.get(key);
        if (d != null && d.version <= version) {
            dirty.remove(key);
        }
        wal.trim(key, version);
        Entry old = live(key, now);
        if (old != null && old.version() > version) {
            return;
        }
        put(key, new Entry(null, version, now, now + tombstoneTtl, true));
    }

    private void put(String key, Entry e) {
        sets++;
        entries.put(key, e);
        while (entries.size() > capacity) {
            Iterator<Map.Entry<String, Entry>> it = entries.entrySet().iterator();
            String victim = it.next().getKey();
            it.remove();
            evictions++;
            Dirty d = dirty.get(victim);
            if (d != null) {
                dirtyEvictions++;
                if (flushOnEviction) {
                    d.urgent = true; // stays in the dirty buffer, flushed next, still readable
                } else {
                    dirty.remove(victim); // the bug: an acknowledged write is gone
                    dirtyDropped++;
                }
            }
        }
    }

    // ------------------------------------------------------------------ leases

    /**
     * Cache-aside read with leases: a hit, a new lease, or "wait".
     *
     * @param key        item id
     * @param now        current time
     * @param leaseMicros how long a lease is valid (it also bounds the wait of others)
     * @return the outcome
     */
    public synchronized LeaseResult getOrLease(String key, long now, long leaseMicros) {
        check();
        Entry e = live(key, now);
        if (e != null && !e.tombstone()) {
            hits++;
            return new LeaseResult.Hit(e);
        }
        misses++;
        Lease l = leases.get(key);
        if (l != null && now < l.expiresAt()) {
            return new LeaseResult.Wait();
        }
        long token = ++leaseSeq;
        leases.put(key, new Lease(token, now + leaseMicros));
        return new LeaseResult.Granted(token);
    }

    /**
     * Fills the cache with the value read under a lease; refused if a delete cancelled the
     * lease (a write happened since the read) or it expired.
     *
     * @param key     item id
     * @param value   value read from the database
     * @param version its version
     * @param token   the lease token
     * @param ttl     time to live
     * @param now     current time
     * @return true if stored
     */
    public synchronized boolean setWithLease(String key, String value, long version, long token, long ttl,
                                             long now) {
        check();
        Lease l = leases.get(key);
        if (l == null || l.token() != token || now >= l.expiresAt()) {
            staleSetsRejected++;
            return false;
        }
        leases.remove(key);
        put(key, new Entry(value, version, now, now + ttl, false));
        return true;
    }

    /**
     * Gives a lease back unused (the holder's database read failed), so the next reader does
     * not wait for it to expire and it does not stay in memory.
     *
     * @param key   item id
     * @param token the lease token
     */
    public synchronized void releaseLease(String key, long token) {
        Lease l = leases.get(key);
        if (l != null && l.token() == token) {
            leases.remove(key);
        }
    }

    // ------------------------------------------------------- single-flight loads

    /**
     * Read-through: become the one loader of a key, unless another load is in flight.
     *
     * @param key        item id
     * @param now        current time
     * @param maxMicros  a load older than this is considered dead and replaced
     * @return true if the caller must load; false if it should wait for the other load
     */
    public synchronized boolean tryStartLoad(String key, long now, long maxMicros) {
        check();
        Long started = loads.get(key);
        if (started != null && now - started < maxMicros) {
            return false;
        }
        loads.put(key, now);
        return true;
    }

    /**
     * Ends a load (after the fill, or after a failure).
     *
     * @param key item id
     */
    public synchronized void endLoad(String key) {
        loads.remove(key);
    }

    /**
     * @param key item id
     * @return true while a load of the key is in flight
     */
    public synchronized boolean loading(String key) {
        check();
        return loads.containsKey(key);
    }

    // ------------------------------------------------------------- write-back

    /** @param on true (default): an evicted dirty entry is flushed first; false drops it (a bug) */
    public synchronized void setFlushOnEviction(boolean on) {
        flushOnEviction = on;
    }

    /** @return dirty records waiting plus keys being flushed (the buffer's memory) */
    public synchronized int dirtyCount() {
        return dirty.size() + inFlight.size();
    }

    /**
     * Appends a write to the node's write-ahead log (before acknowledging it).
     *
     * @param row the write
     */
    public synchronized void walAppend(Row row) {
        check();
        wal.append(row);
    }

    /** @return the node's write-ahead log (on disk: it survives {@link #crash()}) */
    public WriteAheadLog wal() {
        return wal;
    }

    /**
     * Write-back: stores the value as the cached entry and as a dirty record. A second
     * write to a dirty key replaces the record (coalescing).
     *
     * @param key     item id
     * @param value   value
     * @param version its version
     * @param ttl     time to live of the cached entry
     * @param now     current time
     */
    public synchronized void writeDirty(String key, String value, long version, long ttl, long now) {
        check();
        Dirty d = dirty.get(key);
        if (d == null) {
            dirty.put(key, new Dirty(value, version, now));
        } else if (version > d.version) {
            d.value = value;
            d.version = version;
            d.writes++;
            coalesced++;
        }
        Entry old = live(key, now);
        if (old == null || old.version() <= version) {
            put(key, new Entry(value, version, now, now + ttl, false));
        }
    }

    /**
     * Whether a flush should start now.
     *
     * @param now           current time
     * @param intervalMicros the oldest dirty record may wait this long
     * @param batch         a full batch is flushed at once
     * @return true if there is work that is due
     */
    public synchronized boolean flushDue(long now, long intervalMicros, int batch) {
        if (!up || dirty.isEmpty()) {
            return false;
        }
        int ready = 0;
        for (Dirty d : dirty.values()) {
            if (d.notBefore > now) {
                continue;
            }
            if (d.urgent || now - d.firstDirtyAt >= intervalMicros) {
                return true;
            }
            ready++;
        }
        return ready >= batch;
    }

    /**
     * Takes up to {@code max} dirty records to flush, urgent (evicted) ones first. With
     * {@code ordered}, a key whose previous flush is still in flight is skipped, so two
     * versions of one key are never on their way to the database at the same time.
     *
     * @param max     batch size
     * @param ordered one flush in flight per key
     * @param now     current time
     * @return the rows to write
     */
    public synchronized List<Row> takeFlushBatch(int max, boolean ordered, long now) {
        check();
        List<Row> batch = new ArrayList<>();
        for (boolean urgentPass : new boolean[] {true, false}) {
            Iterator<Map.Entry<String, Dirty>> it = dirty.entrySet().iterator();
            while (it.hasNext() && batch.size() < max) {
                Map.Entry<String, Dirty> e = it.next();
                Dirty d = e.getValue();
                if (d.urgent != urgentPass || d.notBefore > now) {
                    continue;
                }
                if (ordered && inFlight.containsKey(e.getKey())) {
                    continue;
                }
                Row row = new Row(e.getKey(), d.value, d.version);
                batch.add(row);
                inFlight.computeIfAbsent(row.key(), k -> new ArrayList<>(1)).add(row);
                it.remove();
            }
        }
        return batch;
    }

    /**
     * The database has the batch: forget the in-flight marks and trim the log.
     *
     * @param batch the rows written
     */
    public synchronized void flushSucceeded(List<Row> batch) {
        for (Row r : batch) {
            endFlight(r);
            wal.trim(r.key(), r.version());
        }
    }

    /** Forgets that a row is on its way; false if a crash or a hand-off already did. */
    private boolean endFlight(Row row) {
        List<Row> rows = inFlight.get(row.key());
        if (rows == null || !rows.remove(row)) {
            return false;
        }
        if (rows.isEmpty()) {
            inFlight.remove(row.key());
        }
        return true;
    }

    /**
     * The batch failed: put each row back as dirty, not before {@code retryAt}, unless a newer
     * write replaced it or the node gave it up meanwhile (a crash, or a hand-off that wrote
     * it to the database).
     *
     * @param batch   the rows
     * @param retryAt earliest retry time (jittered back-off; 0 for at once)
     */
    public synchronized void flushFailed(List<Row> batch, long retryAt) {
        for (Row r : batch) {
            if (endFlight(r) && !dirty.containsKey(r.key())) {
                Dirty d = new Dirty(r.value(), r.version(), retryAt);
                d.notBefore = retryAt;
                dirty.put(r.key(), d);
            }
        }
    }

    /**
     * The newest version of every key the database may not have yet: dirty records and rows
     * whose flush is on its way. Nothing is removed: the caller writes them to the database
     * first, so a failed write loses nothing.
     *
     * @param which the keys wanted
     * @return the rows
     */
    public synchronized List<Row> unflushed(Predicate<String> which) {
        Set<String> keys = new LinkedHashSet<>(dirty.keySet());
        keys.addAll(new TreeSet<>(inFlight.keySet()));
        List<Row> out = new ArrayList<>();
        for (String k : keys) {
            if (which.test(k)) {
                out.add(newestUnflushed(k));
            }
        }
        return out;
    }

    /**
     * Forgets everything about the keys this node no longer owns: dirty records, flushes on
     * their way, log records, cached entries and leases. Call it once the database has the
     * {@link #unflushed} rows of those keys and before the new owner serves them.
     *
     * @param stillOwned decides, per key, whether this node still owns it
     * @return the unflushed rows it held for them
     */
    public synchronized List<Row> handOff(Predicate<String> stillOwned) {
        List<Row> out = unflushed(stillOwned.negate());
        for (Row r : out) {
            dirty.remove(r.key());
            inFlight.remove(r.key());
            wal.trim(r.key(), r.version());
        }
        entries.keySet().removeIf(k -> !stillOwned.test(k));
        leases.keySet().removeIf(k -> !stillOwned.test(k));
        return out;
    }

    // ---------------------------------------------------------------- replicas

    /**
     * Keeps a copy of another node's dirty record (write-back with a replicated buffer): the
     * newest version of the key, under the node that owns the key now.
     *
     * @param primary the node that owns the key
     * @param row     the write
     */
    public synchronized void storeReplica(String primary, Row row) {
        check();
        Replica old = replicas.get(row.key());
        Row newest = old != null && old.row().version() > row.version() ? old.row() : row;
        replicas.put(row.key(), new Replica(primary, newest));
    }

    /**
     * Drops a replica copy once the primary flushed it.
     *
     * @param key     item id
     * @param version flushed version
     */
    public synchronized void dropReplica(String key, long version) {
        Replica r = replicas.get(key);
        if (r != null && r.row().version() <= version) {
            replicas.remove(key);
        }
    }

    /**
     * Every copy held for a primary (when that primary died). The copies stay until
     * {@link #dropReplica} is told that the database has them.
     *
     * @param primary the dead node
     * @return its dirty rows
     */
    public synchronized List<Row> replicasOf(String primary) {
        List<Row> out = new ArrayList<>();
        for (Replica r : replicas.values()) {
            if (r.primary().equals(primary)) {
                out.add(r.row());
            }
        }
        return out;
    }

    // ------------------------------------------------------------------- stats

    /** @return keys cached (values and tombstones) */
    public synchronized int size() {
        return entries.size();
    }

    /**
     * Peeks at an entry without counting or expiring it (tests and examples).
     *
     * @param key item id
     * @return the entry or null
     */
    public synchronized Entry peek(String key) {
        return entries.get(key);
    }

    /** @return the cached keys, least recently used first */
    public synchronized List<String> keys() {
        return new ArrayList<>(entries.keySet());
    }

    /** @return counters as a map */
    public synchronized Map<String, Object> stats() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("node", id);
        m.put("up", up);
        m.put("entries", entries.size());
        m.put("hits", hits);
        m.put("misses", misses);
        m.put("sets", sets);
        m.put("staleSetsRejected", staleSetsRejected);
        m.put("evictions", evictions);
        m.put("dirty", dirty.size());
        m.put("flushing", inFlight.size());
        m.put("coalesced", coalesced);
        m.put("dirtyEvictions", dirtyEvictions);
        m.put("dirtyDropped", dirtyDropped);
        m.put("replicaCopies", replicas.size());
        m.put("walRecords", wal.size());
        m.put("crashes", crashes);
        return m;
    }

    /** @return hits */
    public synchronized long hits() {
        return hits;
    }

    /** @return misses */
    public synchronized long misses() {
        return misses;
    }

    /** @return writes absorbed by an existing dirty record */
    public synchronized long coalesced() {
        return coalesced;
    }

    /** @return dirty records dropped by eviction without a flush (only with the bug) */
    public synchronized long dirtyDropped() {
        return dirtyDropped;
    }

    /** @return dirty records that were evicted from the LRU (and flushed first) */
    public synchronized long dirtyEvictions() {
        return dirtyEvictions;
    }

    /** @return sets refused because the node held something newer or the lease was gone */
    public synchronized long staleSetsRejected() {
        return staleSetsRejected;
    }
}
