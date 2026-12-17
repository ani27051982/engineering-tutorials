package com.tutorials.writepolicies.policy;

import com.tutorials.writepolicies.cache.CacheCluster;
import com.tutorials.writepolicies.cache.CacheNode;
import com.tutorials.writepolicies.cache.CacheUnavailableException;
import com.tutorials.writepolicies.db.Database;
import com.tutorials.writepolicies.db.Row;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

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
 *       the database when the failure is detected).</li>
 * </ul>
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
                db.writeBatch(batch);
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
     */
    public void crashNode(String id) {
        cluster.node(id).crash();
    }

    /**
     * The failure detector removes a node from the ring: its keys move to the next nodes
     * clockwise. With a replicated write-back buffer, the replicas write the dead node's
     * dirty records to the database now.
     *
     * @param id  node id
     * @param now current time
     * @return what happened
     */
    public synchronized Map<String, Object> detectFailure(String id, long now) {
        cluster.ring().remove(id);
        activeFlushes.remove(id);
        int promoted = 0;
        if (policy.durability() == Policy.Durability.REPLICATED) {
            List<Row> rows = new ArrayList<>();
            for (CacheNode n : cluster.nodes()) {
                if (!n.id().equals(id)) {
                    rows.addAll(n.takeReplicasOf(id));
                }
            }
            if (!rows.isEmpty()) {
                db.writeBatch(rows);
                promoted = rows.size();
                stats.replicaPromoted.addAndGet(promoted);
            }
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("removed", id);
        m.put("ring", cluster.ring().nodes());
        m.put("replicaRowsWritten", promoted);
        return m;
    }

    /**
     * Brings a node back: replay its write-ahead log to the database, put it back on the
     * ring, and make the nodes that covered for it hand its keys back (flushing their dirty
     * records of those keys first and dropping their cached copies).
     *
     * @param id           node id
     * @param now          current time
     * @param keepEntries  for a paused node: serve what it cached before (unsafe)
     * @param drainHandoff flush and drop the keys other nodes held meanwhile (false only to
     *                     show the bug)
     * @return what happened
     */
    public synchronized Map<String, Object> restartNode(String id, long now, boolean keepEntries,
                                                        boolean drainHandoff) {
        CacheNode node = cluster.node(id);
        List<Row> log = node.wal().pending();
        if (!log.isEmpty()) {
            db.writeBatch(log);
            node.wal().clear();
            stats.walReplayed.addAndGet(log.size());
        }
        node.resume(keepEntries);
        cluster.ring().add(id);
        List<Row> moved = new ArrayList<>();
        if (drainHandoff) {
            for (CacheNode other : cluster.nodes()) {
                if (!other.id().equals(id) && other.isUp()) {
                    moved.addAll(other.handOff(k -> other.id().equals(cluster.ring().owner(k))));
                }
            }
            if (!moved.isEmpty()) {
                db.writeBatch(moved);
                stats.handoffFlushed.addAndGet(moved.size());
            }
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("restarted", id);
        m.put("walRecordsReplayed", log.size());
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

    void afterFlush(List<Row> batch) {
        if (policy.durability() != Policy.Durability.REPLICATED) {
            return;
        }
        for (Row r : batch) {
            CacheNode replica = cluster.replica(r.key());
            if (replica != null) {
                try {
                    replica.dropReplica(r.key(), r.version());
                } catch (CacheUnavailableException ignored) {
                    // the copy is dropped when that node restarts empty
                }
            }
        }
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
