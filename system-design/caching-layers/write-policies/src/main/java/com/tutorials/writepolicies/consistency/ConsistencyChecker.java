package com.tutorials.writepolicies.consistency;

import com.tutorials.writepolicies.db.Database;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Measures the two anomalies a cache policy can cause, against what clients were told.
 *
 * <ul>
 *   <li><b>Stale read</b>: a read that started after a write of the key was acknowledged,
 *       and returned an older version. This is the guarantee clients usually assume
 *       ("after my write returns, reads see it"), so every policy is measured against it,
 *       even the ones that only promise eventual consistency.</li>
 *   <li><b>Lost write</b>: an acknowledged write whose version (or a newer one) never
 *       reached the database. Only write-back can lose writes, when a node dies with dirty
 *       records it had not flushed, logged or replicated.</li>
 * </ul>
 * In production the same checks run as shadow reads (compare a sample of cache hits with
 * the database) and reconciliation jobs; here the checker sees every operation.
 *
 * @author Animesh Kumar Dubey
 */
public final class ConsistencyChecker {

    private final Map<String, Long> maxAcked = new HashMap<>();
    private final Map<String, List<Long>> ackedVersions = new HashMap<>();
    private final boolean trackLostWrites;
    private long reads;
    private long staleReads;
    private long acked;

    /**
     * Creates a checker.
     *
     * @param trackLostWrites keep every acknowledged version (memory grows with writes; the
     *                        long-running HTTP service passes false)
     */
    public ConsistencyChecker(boolean trackLostWrites) {
        this.trackLostWrites = trackLostWrites;
    }

    /**
     * Call when a read starts.
     *
     * @param key item id
     * @return the version the read must return at least
     */
    public synchronized long expectedAtLeast(String key) {
        return maxAcked.getOrDefault(key, 0L);
    }

    /**
     * Call when a write is acknowledged to its client.
     *
     * @param key     item id
     * @param version its version
     */
    public synchronized void acked(String key, long version) {
        acked++;
        maxAcked.merge(key, version, Math::max);
        if (trackLostWrites) {
            ackedVersions.computeIfAbsent(key, k -> new ArrayList<>()).add(version);
        }
    }

    /**
     * Call when a read returns successfully.
     *
     * @param key      item id
     * @param expected what {@link #expectedAtLeast} said when it started
     * @param version  the version it returned
     * @return true if the read was stale
     */
    public synchronized boolean read(String key, long expected, long version) {
        reads++;
        if (version < expected) {
            staleReads++;
            return true;
        }
        return false;
    }

    /** @return successful reads checked */
    public synchronized long reads() {
        return reads;
    }

    /** @return stale reads seen */
    public synchronized long staleReads() {
        return staleReads;
    }

    /** @return writes acknowledged */
    public synchronized long ackedWrites() {
        return acked;
    }

    /**
     * Acknowledged writes that the database does not have (neither them nor anything newer).
     * Call after the system has flushed everything it still can.
     *
     * @param db the database
     * @return lost writes per key (keys with none are left out)
     */
    public synchronized Map<String, Integer> lostWrites(Database db) {
        if (!trackLostWrites) {
            throw new IllegalStateException("created without lost-write tracking");
        }
        Map<String, Integer> lost = new TreeMap<>();
        for (Map.Entry<String, List<Long>> e : ackedVersions.entrySet()) {
            long stored = db.peek(e.getKey()).version();
            int n = 0;
            for (long v : e.getValue()) {
                if (v > stored) {
                    n++;
                }
            }
            if (n > 0) {
                lost.put(e.getKey(), n);
            }
        }
        return lost;
    }

    /**
     * Total of {@link #lostWrites}.
     *
     * @param db the database
     * @return acknowledged writes lost
     */
    public long lostWriteCount(Database db) {
        return lostWrites(db).values().stream().mapToLong(Integer::longValue).sum();
    }
}
