package com.tutorials.changelog.invalidation;

import com.tutorials.changelog.cache.CacheCluster;
import com.tutorials.changelog.cache.CacheNode;
import com.tutorials.changelog.cache.CacheUnavailableException;
import com.tutorials.changelog.cache.Delete;
import com.tutorials.changelog.db.CacheKeys;
import com.tutorials.changelog.db.Change;
import com.tutorials.changelog.db.CommitLog;
import com.tutorials.changelog.db.Database;
import com.tutorials.changelog.db.LogTruncatedException;
import com.tutorials.changelog.metrics.LatencyHistogram;
import com.tutorials.changelog.support.CrashPlan;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;

/**
 * Follows the commit log and tells the cache nodes what to forget.
 *
 * <p>One round ({@link #pump}): read new log records, turn each into cache keys, put one delete
 * per key into the queue of the node that owns it, send the queues that are full or old enough as
 * packets, and save the log position.
 *
 * <p><b>The position rule.</b> The saved position is the first record that still has a delete
 * without an acknowledgement. After a crash the next invalidator starts there. It may repeat
 * deletes, which is harmless, and it cannot skip one.
 *
 * <p><b>A node that is away.</b> Its deletes become hints, saved together with the position, so
 * one dead node does not hold up the log. When there are more hints than allowed, they are
 * dropped and the node is flushed when it comes back. The node serves again only after hints or
 * flush are done and the log is settled up to where it was when the node came back.
 *
 * <p>All methods lock the object, so a stats request can look at a running invalidator.
 *
 * @author Animesh Kumar Dubey
 */
public final class Invalidator {

    /** When the position is saved. */
    public enum SavePoint {
        /** After the acknowledgement: a crash repeats deletes. */
        AFTER_ACK,
        /** As soon as records are read: a crash loses deletes. Only here to show the bug. */
        BEFORE_SEND
    }

    /** What happens to a node that missed more deletes than the hint bound. */
    public enum Overflow {
        /** Flush what the node had from before; its next reads go to the database. */
        FLUSH_NODE,
        /** Do nothing; old entries stay until their TTL ends. */
        WAIT_FOR_TTL
    }

    /**
     * Settings.
     *
     * @param batchSize          deletes per packet at most
     * @param flushDelayMicros   how long a delete may wait for company
     * @param readLimit          log records read per partition and round
     * @param logLagMicros       age at which a commit becomes visible to the reader
     * @param saveIntervalMicros time between two saves of the position
     * @param maxHints           keys remembered per dead node
     * @param overflow           what to do above that bound
     * @param savePoint          when the position is saved
     */
    public record Config(int batchSize, long flushDelayMicros, int readLimit, long logLagMicros,
                         long saveIntervalMicros, int maxHints, Overflow overflow, SavePoint savePoint) {

        /** @return 50 deletes or 5 ms per packet, position saved every 100 ms, 10,000 hints */
        public static Config standard() {
            return new Config(50, 5_000, 1_000, 0, 100_000, 10_000, Overflow.FLUSH_NODE, SavePoint.AFTER_ACK);
        }

        /**
         * @param size  deletes per packet
         * @param delay flush delay in microseconds
         * @return the same settings with other batching
         */
        public Config batching(int size, long delay) {
            return new Config(size, delay, readLimit, logLagMicros, saveIntervalMicros, maxHints, overflow, savePoint);
        }

        /**
         * @param limit records per partition and round
         * @param lag   log lag in microseconds
         * @return the same settings with other log reading
         */
        public Config reading(int limit, long lag) {
            return new Config(batchSize, flushDelayMicros, limit, lag, saveIntervalMicros, maxHints, overflow,
                    savePoint);
        }

        /**
         * @param interval microseconds between saves, 0 saves in every round
         * @param point    when to save
         * @return the same settings with other saving
         */
        public Config saving(long interval, SavePoint point) {
            return new Config(batchSize, flushDelayMicros, readLimit, logLagMicros, interval, maxHints, overflow,
                    point);
        }

        /**
         * @param max    keys remembered per dead node
         * @param policy what to do above that
         * @return the same settings with another hint bound
         */
        public Config hinting(int max, Overflow policy) {
            return new Config(batchSize, flushDelayMicros, readLimit, logLagMicros, saveIntervalMicros, max, policy,
                    savePoint);
        }
    }

    /**
     * Counters since this invalidator started, and its state now.
     *
     * @param records       log records read
     * @param keys          deletes asked for (one record gives one or more)
     * @param packets       packets sent
     * @param deletes       deletes inside them
     * @param failedPackets packets that a node did not take
     * @param hints         deletes waiting for a dead node now
     * @param nodeFlushes   nodes flushed because too much was missed
     * @param truncations   times the log no longer had the saved position
     */
    public record Stats(long records, long keys, long packets, long deletes, long failedPackets, long hints,
                        long nodeFlushes, long truncations) {
    }

    private final Database db;
    private final CacheCluster cluster;
    private final CheckpointStore store;
    private final Function<Change, Set<String>> mapper;
    private final Config config;
    private final CrashPlan crash;
    private final Map<String, NodeQueue> queues = new LinkedHashMap<>();
    /** Next position to read, per partition. */
    private final long[] next;
    /** Per partition: records read but not settled, with the number of open deletes. */
    private final List<TreeMap<Long, Integer>> unsettled = new ArrayList<>();
    /** Commit to acknowledged delete, one sample per change and key. */
    private final LatencyHistogram delays = new LatencyHistogram(1 << 16);
    private long lastVersion;
    private long lastSave;
    private Checkpoint lastSaved;
    private long records;
    private long keys;
    private long packets;
    private long deletes;
    private long failedPackets;
    private long nodeFlushes;
    private long truncations;

    /**
     * Starts an invalidator from the saved checkpoint, or from the start of the log.
     *
     * @param db      whose log to follow
     * @param cluster where the deletes go
     * @param store   durable place of the position
     * @param config  settings
     * @param crash   where to die
     */
    public Invalidator(Database db, CacheCluster cluster, CheckpointStore store, Config config, CrashPlan crash) {
        this(db, cluster, store, config, crash, CacheKeys::of);
    }

    /**
     * Starts an invalidator with its own mapping from changes to keys.
     *
     * @param db      whose log to follow
     * @param cluster where the deletes go
     * @param store   durable place of the position
     * @param config  settings
     * @param crash   where to die
     * @param mapper  the keys that a change makes old
     */
    public Invalidator(Database db, CacheCluster cluster, CheckpointStore store, Config config, CrashPlan crash,
                       Function<Change, Set<String>> mapper) {
        this.db = db;
        this.cluster = cluster;
        this.store = store;
        this.config = config;
        this.crash = crash;
        this.mapper = mapper;
        this.next = new long[db.partitions()];
        for (int p = 0; p < next.length; p++) {
            unsettled.add(new TreeMap<>());
        }
        for (CacheNode node : cluster.nodes()) {
            queues.put(node.id(), new NodeQueue());
        }
        lastSaved = store.load();
        if (lastSaved != null) {
            restore(lastSaved);
        }
    }

    private void restore(Checkpoint saved) {
        for (int p = 0; p < next.length; p++) {
            next[p] = saved.positions().get(p);
        }
        lastVersion = saved.lastVersion();
        saved.hints().forEach((node, missed) -> {
            queues.get(node).hints.putAll(missed);
            queues.get(node).down = true;
        });
        saved.flushes().forEach((node, version) -> {
            queues.get(node).flushVersion = version;
            queues.get(node).overflowed = true;
            queues.get(node).down = true;
        });
    }

    /**
     * One full round with instant delivery.
     *
     * @param now current time
     */
    public synchronized void pump(long now) {
        poll(now);
        for (List<Packet> due = due(now); !due.isEmpty(); due = due(now)) {
            due.forEach(packet -> send(packet, now));
        }
        welcomeBack();
        save(now);
    }

    /**
     * Reads new log records and queues their deletes.
     *
     * @param now current time
     */
    public synchronized void poll(long now) {
        welcomeBack();
        for (int p = 0; p < next.length; p++) {
            CommitLog log = db.log(p);
            List<Change> batch;
            try {
                batch = log.read(next[p], config.readLimit(), now - config.logLagMicros());
            } catch (LogTruncatedException gone) {
                skipTruncatedLog(p, log);
                continue;
            }
            for (Change change : batch) {
                queue(change, now);
                next[p] = change.position() + 1;
                lastVersion = Math.max(lastVersion, change.version());
                records++;
                crash.reached(Step.RECORD_QUEUED);
            }
        }
        if (config.savePoint() == SavePoint.BEFORE_SEND) {
            save(now);
        }
    }

    /** Nobody can say what was in the removed records, so every node loses its older entries. */
    private void skipTruncatedLog(int partition, CommitLog log) {
        truncations++;
        next[partition] = log.next();
        lastVersion = Math.max(lastVersion, log.lastVersion());
        queues.values().forEach(q -> q.flushVersion = Math.max(q.flushVersion, log.lastVersion()));
        welcomeBack();
    }

    private void queue(Change change, long now) {
        Set<String> old = mapper.apply(change);
        int open = 0;
        for (String key : old) {
            keys++;
            NodeQueue q = queues.get(cluster.owner(key).id());
            if (q.down) {
                hint(q, key, change.version());
            } else {
                q.waiting.computeIfAbsent(key, k -> new QueuedDelete(k, now)).add(change);
                open++;
            }
        }
        if (open > 0) {
            unsettled.get(change.partition()).put(change.position(), open);
        }
    }

    private void hint(NodeQueue q, String key, long version) {
        if (!q.overflowed) {
            q.hints.merge(key, version, Math::max);
            q.overflowed = q.hints.size() > config.maxHints();
        }
        if (q.overflowed) {
            if (config.overflow() == Overflow.FLUSH_NODE) {
                // The log partitions are read one after the other, so a hint that is dropped here can be
                // newer than the delete that broke the bound. The flush must cover the newest of them.
                q.flushVersion = q.hints.values().stream().reduce(Math.max(q.flushVersion, version), Math::max);
            }
            q.hints.clear();
        }
    }

    /**
     * Takes the packets that should leave now: full ones, and ones whose first delete waited long
     * enough. The caller delivers them and then calls {@link #acknowledge} or {@link #failed}.
     *
     * @param now current time
     * @return packets, at most one per node
     */
    public synchronized List<Packet> due(long now) {
        List<Packet> out = new ArrayList<>();
        queues.forEach((node, q) -> {
            if (q.down) {
                return;
            }
            if (!q.hints.isEmpty() && !q.hintsInFlight) {
                List<Delete> missed = q.hints.entrySet().stream().limit(config.batchSize())
                        .map(e -> new Delete(e.getKey(), e.getValue())).toList();
                q.hintsInFlight = true;
                out.add(count(new Packet(node, missed, List.of())));
            } else if (!q.waiting.isEmpty() && (q.waiting.size() >= config.batchSize()
                    || now - q.waiting.firstEntry().getValue().queuedAt >= config.flushDelayMicros())) {
                List<QueuedDelete> batch = q.waiting.values().stream().limit(config.batchSize()).toList();
                batch.forEach(d -> q.waiting.remove(d.key));
                out.add(count(new Packet(node, batch.stream().map(d -> new Delete(d.key, d.version())).toList(),
                        batch)));
            }
        });
        return out;
    }

    private Packet count(Packet packet) {
        packets++;
        deletes += packet.deletes().size();
        crash.reached(Step.PACKET_BUILT);
        return packet;
    }

    private void send(Packet packet, long now) {
        CacheNode node = cluster.node(packet.node());
        try {
            for (Delete delete : packet.deletes()) {
                node.delete(delete, now);
                crash.reached(Step.DELETE_APPLIED);
            }
        } catch (CacheUnavailableException away) {
            failed(packet);
            return;
        }
        acknowledge(packet, now);
    }

    /**
     * The node applied the whole packet.
     *
     * @param packet a packet from {@link #due}
     * @param now    current time
     */
    public synchronized void acknowledge(Packet packet, long now) {
        if (packet.hinted()) {
            NodeQueue q = queues.get(packet.node());
            q.hintsInFlight = false;
            packet.deletes().forEach(d -> q.hints.remove(d.key(), d.version()));
        }
        for (QueuedDelete d : packet.queued()) {
            d.changes.forEach(c -> delays.record(now - c.committedAt()));
        }
        settle(packet.queued());
        crash.reached(Step.PACKET_ACKED);
    }

    /**
     * The node did not answer. It counts as down, and its deletes become hints.
     *
     * @param packet a packet from {@link #due}
     */
    public synchronized void failed(Packet packet) {
        failedPackets++;
        NodeQueue q = queues.get(packet.node());
        q.down = true;
        q.openAfter = null;
        q.hintsInFlight = false;
        List<QueuedDelete> lost = new ArrayList<>(packet.queued());
        lost.addAll(q.waiting.values());
        q.waiting.clear();
        lost.forEach(d -> hint(q, d.key, d.version()));
        settle(lost);
    }

    private void settle(List<QueuedDelete> done) {
        for (QueuedDelete d : done) {
            for (Change c : d.changes) {
                unsettled.get(c.partition()).computeIfPresent(c.position(), (pos, open) -> open == 1 ? null : open - 1);
            }
        }
    }

    /**
     * Brings nodes that answer again back into service: flush if too much was missed, wait (over
     * as many rounds as it takes) until hints and log are done, open.
     */
    private void welcomeBack() {
        queues.forEach((id, q) -> {
            CacheNode node = cluster.node(id);
            if (!node.isReachable()) {
                return;
            }
            try {
                catchUp(node, q);
            } catch (CacheUnavailableException cutAgain) {
                // The node answered a moment ago and is gone again. Hints and flush are still noted here,
                // so everything starts over when it is back.
                q.openAfter = null;
            }
        });
    }

    private void catchUp(CacheNode node, NodeQueue q) {
        long returns = node.returns();
        // A node can go and come back while it is still catching up. Then more was missed than before.
        boolean backAgain = q.openAfter != null && q.returns != returns;
        if (backAgain || q.openAfter == null && (q.down || !node.isOpen())) {
            q.down = false;
            q.returns = returns;
            q.openAfter = new long[next.length];
            for (int p = 0; p < next.length; p++) {
                q.openAfter[p] = db.log(p).next();
            }
        }
        if (q.flushVersion > 0) {
            node.flushOlderThan(q.flushVersion);
            q.flushVersion = 0;
            nodeFlushes++;
            crash.reached(Step.NODE_FLUSHED);
        }
        if (q.openAfter != null && q.hints.isEmpty() && settledUpTo(q.openAfter)) {
            node.open(lastVersion);
            q.openAfter = null;
            q.overflowed = false;
            crash.reached(Step.NODE_OPENED);
        }
    }

    private boolean settledUpTo(long[] target) {
        for (int p = 0; p < target.length; p++) {
            if (position(p) < target[p]) {
                return false;
            }
        }
        return true;
    }

    private long position(int partition) {
        TreeMap<Long, Integer> open = unsettled.get(partition);
        return open.isEmpty() ? next[partition] : open.firstKey();
    }

    /**
     * Saves the position if it changed and the save interval is over.
     *
     * @param now current time
     */
    public synchronized void save(long now) {
        if (now - lastSave < config.saveIntervalMicros()) {
            return;
        }
        List<Long> positions = config.savePoint() == SavePoint.AFTER_ACK ? positions()
                : Arrays.stream(next).boxed().toList();
        Map<String, Map<String, Long>> hints = new HashMap<>();
        Map<String, Long> flushes = new HashMap<>();
        queues.forEach((node, q) -> {
            if (!q.hints.isEmpty()) {
                hints.put(node, new LinkedHashMap<>(q.hints));
            }
            if (q.flushVersion > 0) {
                flushes.put(node, q.flushVersion);
            }
        });
        Checkpoint checkpoint = new Checkpoint(positions, hints, flushes, lastVersion);
        if (!checkpoint.equals(lastSaved)) {
            store.save(checkpoint);
            lastSaved = checkpoint;
            lastSave = now;
            crash.reached(Step.POSITION_SAVED);
        }
    }

    /** @return per partition, the first position that is not settled */
    public synchronized List<Long> positions() {
        List<Long> out = new ArrayList<>();
        for (int p = 0; p < next.length; p++) {
            out.add(position(p));
        }
        return out;
    }

    /**
     * How far the caches can be behind the database.
     *
     * @param now current time
     * @return records and age of the oldest change that is not settled
     */
    public LogLag lag(long now) {
        return LogLag.of(db, positions(), now);
    }

    /** @return time from commit to acknowledged delete, one sample per change and key */
    public LatencyHistogram delays() {
        return delays;
    }

    /** @return the counters */
    public synchronized Stats stats() {
        long waiting = queues.values().stream().mapToLong(q -> q.hints.size()).sum();
        return new Stats(records, keys, packets, deletes, failedPackets, waiting, nodeFlushes, truncations);
    }
}
