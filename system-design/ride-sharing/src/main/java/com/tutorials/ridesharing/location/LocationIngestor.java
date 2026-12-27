package com.tutorials.ridesharing.location;

import com.tutorials.ridesharing.geo.GeoPoint;
import com.tutorials.ridesharing.geo.Geohash;
import com.tutorials.ridesharing.index.DriverIndex;
import com.tutorials.ridesharing.location.LatestLocationStore.LocationRecord;
import com.tutorials.ridesharing.metrics.LatencyHistogram;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

/**
 * The high-rate location path: pings in, the dispatch index out.
 *
 * <p>Every online driver pings every few seconds, so this path carries by far the most
 * traffic of the whole system (a large city: tens of thousands of pings per second), while
 * matching is rare and slow by comparison. The design keeps the two apart:
 * <ol>
 *   <li>{@link #ping} routes the ping to a partition by geo cell ({@link CellPartitionMap})
 *       and drops it into that partition's <em>mailbox</em>: a concurrent map from driver to
 *       its newest pending ping. It never takes the index lock, never waits for a match and
 *       never blocks: a second ping from the same driver before the drain simply replaces
 *       the first (<em>coalescing</em>, newest wins), and a full mailbox sheds the ping
 *       (the next one, a few seconds later, will carry a newer position anyway).</li>
 *   <li>{@link #drain} (one worker per partition in production) applies the pending pings to
 *       the partition's {@link LatestLocationStore} and the shared {@link DriverIndex} that
 *       matching searches. It batches index updates, so matching contends with one drain per
 *       partition rather than with every phone.</li>
 *   <li>{@link #expire} removes drivers whose last ping is older than the TTL, from both the
 *       store and the index, so a phone that went silent stops receiving offers.</li>
 * </ol>
 * The trade-off is freshness: the index is behind the phones by up to one drain interval
 * (eventual consistency, measured as the drain lag). A driver's position is still monotonic:
 * a reordered older ping is dropped by its sequence number.
 *
 * @author Animesh Kumar Dubey
 */
public final class LocationIngestor {

    /** What {@link #ping} did with a ping. */
    public enum PingResult {
        /** Waiting in the mailbox for the next drain. */
        QUEUED,
        /** Replaced an older pending ping from the same driver. */
        COALESCED,
        /** Dropped: not newer than a ping already pending (duplicate or reordered). */
        STALE,
        /** Dropped: the partition's mailbox was full. */
        SHED
    }

    /** Fine cells used to measure load (precision 6, about 0.6 x 1.2 km at the equator). */
    public static final int LOAD_PRECISION = 6;

    private final CellPartitionMap map;
    private final DriverIndex index;
    private final Clock clock;
    private final int mailboxCapacity;
    private final List<ConcurrentHashMap<String, LocationRecord>> mailboxes = new ArrayList<>();
    private final List<LatestLocationStore> stores = new ArrayList<>();
    private final ConcurrentHashMap<String, Integer> owner = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Long> appliedSeq = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, LongAdder> pingsByCell = new ConcurrentHashMap<>();
    private final LongAdder received = new LongAdder();
    private final LongAdder coalesced = new LongAdder();
    private final LongAdder stale = new LongAdder();
    private final LongAdder shed = new LongAdder();
    private final LongAdder applied = new LongAdder();
    private final LongAdder expired = new LongAdder();
    private final long[] appliedByPartition;
    private final LatencyHistogram applyLag = new LatencyHistogram();

    /**
     * @param map             cell to partition routing
     * @param index           the search index matching reads
     * @param ttl             how long a position stays valid without a newer ping
     * @param clock           injected clock (receive times, expiry)
     * @param mailboxCapacity most drivers waiting per partition between two drains
     */
    public LocationIngestor(CellPartitionMap map, DriverIndex index, Duration ttl, Clock clock, int mailboxCapacity) {
        if (mailboxCapacity < 1) {
            throw new IllegalArgumentException("mailboxCapacity must be >= 1");
        }
        this.map = map;
        this.index = index;
        this.clock = clock;
        this.mailboxCapacity = mailboxCapacity;
        for (int p = 0; p < map.partitions(); p++) {
            mailboxes.add(new ConcurrentHashMap<>());
            stores.add(new LatestLocationStore(ttl));
        }
        this.appliedByPartition = new long[map.partitions()];
    }

    /**
     * Accepts a ping without blocking.
     *
     * @param driverId the driver
     * @param point    its position
     * @param seq      the app's sequence number, increasing per driver
     * @return what happened to it
     */
    public PingResult ping(String driverId, GeoPoint point, long seq) {
        received.increment();
        String fine = Geohash.encode(point, LOAD_PRECISION);
        pingsByCell.computeIfAbsent(fine, c -> new LongAdder()).increment();
        int p = map.partitionOf(fine);
        ConcurrentHashMap<String, LocationRecord> box = mailboxes.get(p);
        LocationRecord next = new LocationRecord(driverId, point, seq, clock.instant());
        PingResult[] result = {PingResult.QUEUED};
        if (!box.containsKey(driverId) && box.size() >= mailboxCapacity) {
            shed.increment();
            return PingResult.SHED;
        }
        box.merge(driverId, next, (old, fresh) -> {
            if (fresh.seq() <= old.seq()) {
                result[0] = PingResult.STALE;
                return old;
            }
            result[0] = PingResult.COALESCED;
            return fresh;
        });
        if (result[0] == PingResult.STALE) {
            stale.increment();
        } else if (result[0] == PingResult.COALESCED) {
            coalesced.increment();
        }
        return result[0];
    }

    /**
     * Applies one partition's pending pings to its store and to the index.
     *
     * @param partition the partition
     * @return pings applied
     */
    public int drain(int partition) {
        ConcurrentHashMap<String, LocationRecord> box = mailboxes.get(partition);
        LatestLocationStore store = stores.get(partition);
        List<String> drivers = new ArrayList<>(box.keySet());
        drivers.sort(null); // a fixed order keeps simulations repeatable
        Instant now = clock.instant();
        int n = 0;
        for (String driver : drivers) {
            LocationRecord r = box.remove(driver);
            if (r == null) {
                continue;
            }
            // Per-driver order holds across partitions too: a late ping from the cell the
            // driver just left must not move it back. Check and writes are one step per driver
            // (compute runs alone for its key), because the workers of two partitions can hold
            // pings of the same driver at the same moment.
            boolean[] fresh = {false};
            appliedSeq.compute(driver, (id, last) -> {
                if ((last != null && r.seq() <= last) || store.put(r) == LatestLocationStore.PutResult.STALE) {
                    return last;
                }
                Integer before = owner.put(id, partition);
                if (before != null && before != partition) {
                    stores.get(before).remove(id); // the driver crossed into this partition's cells
                }
                index.upsert(id, r.point());
                fresh[0] = true;
                return r.seq();
            });
            if (!fresh[0]) {
                stale.increment();
                continue;
            }
            applyLag.record(Math.max(0, Duration.between(r.receivedAt(), now).toNanos() / 1_000));
            n++;
        }
        applied.add(n);
        synchronized (appliedByPartition) {
            appliedByPartition[partition] += n;
        }
        return n;
    }

    /**
     * Drains every partition.
     *
     * @return pings applied
     */
    public int drainAll() {
        int n = 0;
        for (int p = 0; p < mailboxes.size(); p++) {
            n += drain(p);
        }
        return n;
    }

    /**
     * Removes drivers whose last ping is older than the TTL from the stores and the index.
     *
     * @return the drivers removed, sorted
     */
    public List<String> expire() {
        Instant now = clock.instant();
        List<String> gone = new ArrayList<>();
        for (int p = 0; p < stores.size(); p++) {
            for (String driver : stores.get(p).expire(now)) {
                int partition = p;
                // The same per-driver step as in drain(): a ping applied since the sweep keeps the driver.
                appliedSeq.computeIfPresent(driver, (id, last) -> {
                    if (stores.get(partition).get(id, now).isPresent() || !owner.remove(id, partition)) {
                        return last;
                    }
                    index.remove(id);
                    gone.add(id);
                    return null; // forget the sequence: a restarted app may count from 1 again
                });
            }
        }
        gone.sort(null);
        expired.add(gone.size());
        return gone;
    }

    /**
     * @param driverId the driver
     * @return true if its last applied ping is still within the TTL
     */
    public boolean isFresh(String driverId) {
        Integer p = owner.get(driverId);
        return p != null && stores.get(p).get(driverId, clock.instant()).isPresent();
    }

    /** @return pings waiting in all mailboxes */
    public int pending() {
        int n = 0;
        for (ConcurrentHashMap<String, LocationRecord> box : mailboxes) {
            n += box.size();
        }
        return n;
    }

    /** @return pings received per fine cell (precision 6) since the last reset, sorted */
    public Map<String, Long> pingsByCell() {
        Map<String, Long> out = new TreeMap<>();
        pingsByCell.forEach((cell, n) -> out.put(cell, n.sum()));
        return out;
    }

    /** Starts a new load measurement window. */
    public void resetLoad() {
        pingsByCell.clear();
    }

    /** @return pings applied per partition since creation */
    public long[] appliedByPartition() {
        synchronized (appliedByPartition) {
            return appliedByPartition.clone();
        }
    }

    /** @return time from receiving a ping to applying it to the index (the index's staleness) */
    public LatencyHistogram applyLag() {
        return applyLag;
    }

    /** @return the routing map */
    public CellPartitionMap map() {
        return map;
    }

    /** @return the search index */
    public DriverIndex index() {
        return index;
    }

    /** @return pings received */
    public long received() {
        return received.sum();
    }

    /** @return pings that replaced an older pending one */
    public long coalesced() {
        return coalesced.sum();
    }

    /** @return pings dropped as not newer */
    public long stale() {
        return stale.sum();
    }

    /** @return pings dropped because a mailbox was full */
    public long shed() {
        return shed.sum();
    }

    /** @return pings applied to the index */
    public long applied() {
        return applied.sum();
    }

    /** @return drivers removed by expiry */
    public long expired() {
        return expired.sum();
    }
}
