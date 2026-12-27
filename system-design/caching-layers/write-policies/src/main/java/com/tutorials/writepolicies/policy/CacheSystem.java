package com.tutorials.writepolicies.policy;

import com.tutorials.writepolicies.cache.CacheCluster;
import com.tutorials.writepolicies.cache.CacheNode;
import com.tutorials.writepolicies.db.Database;
import com.tutorials.writepolicies.db.DbException;
import com.tutorials.writepolicies.db.Row;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReadWriteLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Predicate;

/**
 * One cache deployment: a policy, a partitioned cache tier and the database behind it.
 *
 * <p>It creates the {@link Operation}s for reads and writes ({@link #read}, {@link #write}),
 * hands out background work ({@link #background}: write-back flushes, refresh-ahead
 * reloads, invalidation retries) and runs the node life cycle ({@link #crashNode},
 * {@link #detectFailure}, {@link #restartNode}). What each policy does when a node is lost:
 * <ul>
 *   <li>cache-aside, read-through, write-through, refresh-ahead: nothing is lost (the
 *       database has everything); the node's keys are cold misses on their new owners;
 *       invalidations that could not reach it are queued and retried;</li>
 *   <li>write-back: acknowledged writes still in the node's dirty buffer are lost, unless
 *       the node logged them (replayed at restart) or copied them to a replica (written to
 *       the database when the failure is detected, or when the node restarts before that).</li>
 * </ul>
 * A change of the ring writes what must not be lost to the database first and forgets it only
 * after the commit: when that write fails, nothing is lost, the ring stays as it was, and
 * the call can be repeated. No operation runs a step during the change, so no reader can
 * cache an old row between the two. (One process can lock its operations out; a real cluster
 * blocks the moving keys, or gives every node a membership epoch, for the same reason.)
 *
 * @author Animesh Kumar Dubey
 */
public final class CacheSystem {

    private record PendingInvalidation(String key, long version, int attempt, long dueAt) {
    }

    private final Policy policy;
    private final Settings settings;
    private final Database db;
    private final CacheCluster cluster;
    private final Versions versions;
    private final Random random;
    private final SystemStats stats = new SystemStats();

    private final Map<String, PendingInvalidation> invalidations = new LinkedHashMap<>();
    private final Set<String> refreshQueue = new LinkedHashSet<>();
    private final Set<String> refreshing = new LinkedHashSet<>();
    private final Map<String, Integer> activeFlushes = new HashMap<>();
    private final Map<String, Integer> flushFailuresInARow = new HashMap<>();
    /** Shared by every operation step, exclusive while the ring changes. Taken before the monitor. */
    private final ReadWriteLock membership = new ReentrantReadWriteLock();

    /**
     * Wires a deployment.
     *
     * @param policy   the read and write policy
     * @param settings the knobs (copied)
     * @param db       the database
     * @param cluster  the cache tier
     */
    public CacheSystem(Policy policy, Settings settings, Database db, CacheCluster cluster) {
        this.policy = policy;
        this.settings = settings.copy();
        this.db = db;
        this.cluster = cluster;
        this.versions = new Versions();
        this.random = new Random(settings.seed);
        for (CacheNode n : cluster.nodes()) {
            n.setFlushOnEviction(this.settings.flushOnEviction);
        }
    }

    // ------------------------------------------------------------ operations

    /**
     * A read of one item.
     *
     * @param key item id
     * @return the operation (not started)
     */
    public Operation read(String key) {
        return switch (policy.read()) {
            case ASIDE, ASIDE_VERSIONED, ASIDE_LEASES -> new AsideRead(this, key);
            default -> new ThroughRead(this, key);
        };
    }

    /**
     * A write of one item. Its version is taken now.
     *
     * @param key   item id
     * @param value new value
     * @return the operation (not started)
     */
    public Operation write(String key, String value) {
        return switch (policy.write()) {
            case BACK -> new WriteBackWrite(this, key, value);
            case CACHE_FIRST -> new CacheFirstWrite(this, key, value);
            default -> new DbFirstWrite(this, key, value);
        };
    }

    /**
     * Background work that is due: flushes of nodes whose dirty buffer is due (at most
     * {@link Settings#maxConcurrentFlushes} per node), queued refresh-ahead reloads, and
     * invalidation retries whose back-off has passed.
     *
     * @param now current time
     * @return operations to run (concurrently with requests)
     */
    public synchronized List<Operation> background(long now) {
        List<Operation> out = new ArrayList<>();
        if (policy.writeBack()) {
            for (String id : cluster.ring().nodes()) {
                CacheNode n = cluster.node(id);
                int active = activeFlushes.getOrDefault(id, 0);
                if (active < settings.maxConcurrentFlushes
                        && n.flushDue(now, settings.flushIntervalMicros, settings.flushBatch)) {
                    activeFlushes.put(id, active + 1);
                    out.add(new FlushOp(this, n));
                }
            }
        }
        for (String key : refreshQueue) {
            out.add(new RefreshOp(this, key));
        }
        refreshQueue.clear();
        var it = invalidations.values().iterator();
        while (it.hasNext()) {
            PendingInvalidation p = it.next();
            if (p.dueAt() <= now) {
                out.add(new InvalidateOp(this, p.key(), p.version(), p.attempt()));
                it.remove();
            }
        }
        return out;
    }

    /**
     * Flushes every dirty buffer now, ignoring intervals and back-offs (a graceful
     * shutdown, the end of a test). Admin path: no latency is modelled.
     *
     * @return rows written
     * @throws com.tutorials.writepolicies.db.DbException if the database refuses a batch; its
     *         records are dirty again and the background flush retries them
     */
    public synchronized int flushAll() {
        int rows = 0;
        for (String id : cluster.ring().nodes()) {
            CacheNode n = cluster.node(id);
            if (!n.isUp()) {
                continue;
            }
            List<Row> batch;
            while (!(batch = n.takeFlushBatch(Integer.MAX_VALUE, false, Long.MAX_VALUE)).isEmpty()) {
                try {
                    db.writeBatch(batch);
                } catch (DbException e) {
                    stats.flushFailures.incrementAndGet();
                    n.flushFailed(batch, 0);
                    throw e;
                }
                n.flushSucceeded(batch);
                afterFlush(batch);
                stats.flushedRows.addAndGet(batch.size());
                rows += batch.size();
            }
        }
        return rows;
    }

    // ------------------------------------------------------------ node life cycle

    /**
     * A cache node's process dies. It stays on the ring (requests to it fail) until
     * {@link #detectFailure}.
     *
     * @param id node id
     * @return dirty records that were in its memory
     */
    public int crashNode(String id) {
        return cluster.node(id).crash();
    }

    /**
     * The failure detector removes a node from the ring: its keys move to the next nodes
     * clockwise. With a replicated write-back buffer, the replicas write the dead node's
     * dirty records to the database first.
     *
     * @param id  node id
     * @param now current time
     * @return what happened
     * @throws IllegalStateException if the node answers: removing a live node would strand its
     *                               dirty records
     * @throws DbException           if the replicas' rows cannot be written: the copies are kept
     *                               and the node stays on the ring, so call it again
     */
    public Map<String, Object> detectFailure(String id, long now) {
        membership.writeLock().lock();
        try {
            return removeFromRing(id);
        } finally {
            membership.writeLock().unlock();
        }
    }

    private synchronized Map<String, Object> removeFromRing(String id) {
        if (cluster.node(id).isUp()) {
            throw new IllegalStateException(id + " still answers");
        }
        List<Row> copies = replicaCopiesOf(id);
        writeFirst(copies);
        stats.replicaPromoted.addAndGet(copies.size());
        cluster.ring().remove(id);
        activeFlushes.remove(id);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("removed", id);
        m.put("ring", cluster.ring().nodes());
        m.put("replicaRowsWritten", copies.size());
        return m;
    }

    /** The dirty records other nodes keep for {@code id} (none unless the buffer is replicated). */
    private List<Row> replicaCopiesOf(String id) {
        List<Row> rows = new ArrayList<>();
        for (CacheNode n : cluster.nodes()) {
            if (!n.id().equals(id)) {
                rows.addAll(n.replicasOf(id));
            }
        }
        return rows;
    }

    /** One transaction for rows a node change must not lose; then their replica copies can go. */
    private void writeFirst(List<Row> rows) {
        if (!rows.isEmpty()) {
            db.writeBatch(rows);
            afterFlush(rows);
        }
    }

    /**
     * Brings a node back. First everything only this node or its replicas know goes to the
     * database: its write-ahead log, the dirty records it still has (it was only cut off, not
     * dead) and the copies its replicas hold (it restarted before the failure was detected).
     * Then it rejoins the ring, and the nodes that covered for it hand its keys back: their
     * dirty records of those keys, also those whose flush is on its way, go to the database
     * and their cached copies are dropped.
     *
     * @param id           node id
     * @param now          current time
     * @param keepEntries  for a paused node: serve what it cached before (unsafe)
     * @param drainHandoff flush and drop the keys other nodes held meanwhile (false only to
     *                     show the bug)
     * @return what happened
     * @throws DbException if the database refuses the rows: nothing is lost, the node is as it
     *                     was before (on or off the ring), so call it again
     */
    public Map<String, Object> restartNode(String id, long now, boolean keepEntries, boolean drainHandoff) {
        membership.writeLock().lock();
        try {
            return rejoin(id, keepEntries, drainHandoff);
        } finally {
            membership.writeLock().unlock();
        }
    }

    private synchronized Map<String, Object> rejoin(String id, boolean keepEntries, boolean drainHandoff) {
        CacheNode node = cluster.node(id);
        List<Row> log = node.wal().pending();
        List<Row> buffered = node.unflushed(k -> true);
        List<Row> copies = replicaCopiesOf(id);
        List<Row> own = new ArrayList<>(log);
        own.addAll(buffered);
        own.addAll(copies);
        writeFirst(own);
        node.wal().clear();
        stats.walReplayed.addAndGet(log.size());
        stats.replicaPromoted.addAndGet(copies.size());

        boolean wasOnTheRing = cluster.ring().nodes().contains(id);
        cluster.ring().add(id);
        List<Row> moved = new ArrayList<>();
        if (drainHandoff) {
            Map<CacheNode, Predicate<String>> stillOwned = new LinkedHashMap<>();
            for (CacheNode other : cluster.nodes()) {
                if (other != node && other.isUp()) {
                    Predicate<String> owns = k -> other.id().equals(cluster.ring().owner(k));
                    stillOwned.put(other, owns);
                    moved.addAll(other.unflushed(owns.negate()));
                }
            }
            try {
                writeFirst(moved);
            } catch (DbException e) {
                if (!wasOnTheRing) {
                    cluster.ring().remove(id);
                }
                throw e;
            }
            stillOwned.forEach(CacheNode::handOff);
            stats.handoffFlushed.addAndGet(moved.size());
        }
        node.resume(keepEntries);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("restarted", id);
        m.put("walRecordsReplayed", log.size());
        m.put("bufferedRowsWritten", buffered.size());
        m.put("replicaRowsWritten", copies.size());
        m.put("handoffRowsFlushed", moved.size());
        m.put("ring", cluster.ring().nodes());
        return m;
    }

    /**
     * Brings a node back with keepEntries false and the handoff drained.
     *
     * @param id  node id
     * @param now current time
     * @return what happened
     */
    public Map<String, Object> restartNode(String id, long now) {
        return restartNode(id, now, false, true);
    }

    // -------------------------------------------------- hooks used by operations

    synchronized void queueInvalidation(String key, long version, long now, int attempt) {
        if (attempt > 30) {
            return; // the TTL is the last line of defence
        }
        PendingInvalidation old = invalidations.get(key);
        if (old != null && old.version() >= version) {
            return;
        }
        if (attempt == 1) {
            stats.invalidationsQueued.incrementAndGet();
        }
        invalidations.put(key, new PendingInvalidation(key, version, attempt,
                now + settings.retry.delay(attempt, random)));
    }

    synchronized void requestRefresh(String key) {
        if (refreshing.add(key)) {
            refreshQueue.add(key);
        }
    }

    synchronized void refreshEnded(String key) {
        refreshing.remove(key);
    }

    synchronized void flushEnded(CacheNode node, boolean ok) {
        activeFlushes.computeIfPresent(node.id(), (k, n) -> n > 1 ? n - 1 : null);
        if (ok) {
            flushFailuresInARow.remove(node.id());
        } else {
            flushFailuresInARow.merge(node.id(), 1, Integer::sum);
        }
    }

    synchronized int flushFailuresInARow(CacheNode node) {
        return flushFailuresInARow.getOrDefault(node.id(), 0);
    }

    /**
     * The database committed a batch that {@code node} handed out before it had restarted more
     * than {@code restarts} times.
     */
    void batchLanded(CacheNode node, long restarts, List<Row> batch, long now) {
        node.flushSucceeded(batch);
        afterFlush(batch);
        stats.flushedRows.addAndGet(batch.size());
        for (Row r : batch) {
            // The node crashed or lost the key while the batch was on its way: whoever serves the
            // key now may have loaded the row from before this commit.
            if (!stillServes(node, restarts, r.key())) {
                queueInvalidation(r.key(), r.version(), now, 1);
            }
        }
    }

    void afterFlush(List<Row> batch) {
        for (Row r : batch) {
            dropCopies(r.key(), r.version());
        }
    }

    /** The database has this version of a key: replicas can forget it. */
    void dropCopies(String key, long version) {
        if (policy.durability() != Policy.Durability.REPLICATED) {
            return;
        }
        for (CacheNode n : cluster.nodes()) { // every node: the ring may have changed since the copy was made
            n.dropReplica(key, version);
        }
    }

    /** Held (shared) by an operation during each step; the ring changes only between steps. */
    Lock membership() {
        return membership.readLock();
    }

    /**
     * Whether a fill for a miss on {@code node} may still be stored there: the node owns the
     * key and did not restart since, so it still holds the lease or tombstone that decides.
     */
    boolean stillServes(CacheNode node, long restarts, String key) {
        return node.id().equals(cluster.ring().owner(key)) && node.restarts() == restarts;
    }

    synchronized Random random() {
        return random;
    }

    // ------------------------------------------------------------- accessors

    /** @return the policy */
    public Policy policy() {
        return policy;
    }

    /** @return the settings in use */
    public Settings settings() {
        return settings;
    }

    /** @return the database */
    public Database db() {
        return db;
    }

    /** @return the cache tier */
    public CacheCluster cluster() {
        return cluster;
    }

    /** @return the version source */
    public Versions versions() {
        return versions;
    }

    /** @return the policy-level counters */
    public SystemStats stats() {
        return stats;
    }

    /** @return dirty records waiting or in flight, over every node */
    public int dirtyEntries() {
        int n = 0;
        for (CacheNode c : cluster.nodes()) {
            n += c.dirtyCount();
        }
        return n;
    }

    /** @return invalidations waiting for a retry */
    public synchronized int pendingInvalidations() {
        return invalidations.size();
    }

    /** @return counters of the policy, every node and the database */
    public Map<String, Object> describe() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("policy", policy.id());
        m.put("read", policy.read().name());
        m.put("write", policy.write().name());
        m.put("durability", policy.durability().name());
        m.put("ring", cluster.ring().nodes());
        m.put("dirtyEntries", dirtyEntries());
        m.put("pendingInvalidations", pendingInvalidations());
        m.put("counters", stats.asMap());
        List<Object> nodes = new ArrayList<>();
        for (CacheNode n : cluster.nodes()) {
            nodes.add(n.stats());
        }
        m.put("nodes", nodes);
        m.put("database", db.stats());
        return m;
    }
}
