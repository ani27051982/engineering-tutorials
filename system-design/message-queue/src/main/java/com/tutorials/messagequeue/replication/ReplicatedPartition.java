package com.tutorials.messagequeue.replication;

import com.tutorials.messagequeue.log.OffsetOutOfRangeException;
import com.tutorials.messagequeue.log.TopicPartition;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.IntPredicate;

/**
 * One partition replicated over several brokers: a leader, followers that copy from it,
 * the in-sync replica set (ISR) and the high watermark (the durability core of Kafka).
 *
 * <ul>
 *   <li><b>Leader and followers.</b> Producers write to the leader only. Each follower
 *       fetches from its own log end offset (LEO); that fetch offset tells the leader how far
 *       the follower got.</li>
 *   <li><b>ISR.</b> Replicas that caught up with the leader within
 *       {@code replicaLagTimeMaxMs}. A follower that stops fetching (crash, long GC pause)
 *       is dropped; one that catches up again rejoins.</li>
 *   <li><b>High watermark (HW).</b> The smallest LEO in the ISR: everything below it is on
 *       every in-sync replica, so it survives the loss of any one of them. Consumers only see
 *       records below the HW, and {@code acks=all} answers once the HW passed the record.</li>
 *   <li><b>{@code min.insync.replicas}.</b> An {@code acks=all} write is refused while the ISR
 *       is smaller, trading availability for durability.</li>
 *   <li><b>Leader election.</b> When the leader dies the first live ISR member takes over
 *       (clean, no committed record lost). With none, the partition is offline unless
 *       <b>unclean election</b> is on: then any live replica leads and whatever it lacked is
 *       gone for good. Every election bumps the <b>leader epoch</b>; followers truncate to
 *       the point where their log diverges from the new leader's.</li>
 * </ul>
 * Time is passed in explicitly (epoch milliseconds) so tests and the load simulation run
 * on a virtual clock.
 *
 * @author Animesh Kumar Dubey
 */
public final class ReplicatedPartition {

    /** {@link #leader()} when the partition is offline. */
    public static final int NO_LEADER = -1;
    /** Target broker meaning "whoever leads now" (the HTTP API looks the leader up for you). */
    public static final int ANY_BROKER = -1;

    private final TopicPartition id;
    private final List<Integer> replicas;
    private final int minInsyncReplicas;
    private final boolean uncleanLeaderElection;
    private final long replicaLagTimeMaxMs;
    private final Map<Integer, ReplicaLog> logs = new TreeMap<>();
    private final Set<Integer> isr = new TreeSet<>();
    private int leader;
    private int leaderEpoch;

    // The leader's view of each follower (reset on every election).
    private final Map<Integer, Long> followerFetchOffset = new HashMap<>();
    private final Map<Integer, Long> lastCaughtUpMs = new HashMap<>();
    private final Map<Integer, Long> lastFetchLeaderLeo = new HashMap<>();
    private final Map<Integer, Long> lastFetchMs = new HashMap<>();
    // Leader epoch each follower last reconciled its log with; -1 forces a truncation check.
    private final Map<Integer, Integer> followerEpoch = new HashMap<>();

    private int isrShrinks;
    private int isrExpands;
    private int elections;
    private int uncleanElections;

    /**
     * Creates a partition whose first replica leads and whose ISR is every replica.
     *
     * @param id                    topic and partition
     * @param replicas              broker ids; the first is the preferred leader
     * @param minInsyncReplicas     smallest ISR that still accepts {@code acks=all}
     * @param uncleanLeaderElection allow an out-of-sync replica to lead (availability over durability)
     * @param replicaLagTimeMaxMs   a follower not caught up for longer leaves the ISR
     * @param nowMs                 current time
     */
    public ReplicatedPartition(TopicPartition id, List<Integer> replicas, int minInsyncReplicas,
                               boolean uncleanLeaderElection, long replicaLagTimeMaxMs, long nowMs) {
        if (replicas.isEmpty() || Set.copyOf(replicas).size() != replicas.size()) {
            throw new IllegalArgumentException("replicas must be distinct and non-empty");
        }
        if (minInsyncReplicas < 1 || minInsyncReplicas > replicas.size()) {
            throw new IllegalArgumentException("min.insync.replicas must be between 1 and the replication factor");
        }
        this.id = id;
        this.replicas = List.copyOf(replicas);
        this.minInsyncReplicas = minInsyncReplicas;
        this.uncleanLeaderElection = uncleanLeaderElection;
        this.replicaLagTimeMaxMs = replicaLagTimeMaxMs;
        for (int r : replicas) {
            logs.put(r, new ReplicaLog(r));
            isr.add(r);
            followerEpoch.put(r, 0);
        }
        this.leader = replicas.getFirst();
        resetFollowerTracking(nowMs);
    }

    // ------------------------------------------------------------------ produce

    /**
     * Appends a batch on the leader.
     *
     * @param targetBroker  the broker the producer sent it to ({@link #ANY_BROKER} for "the leader")
     * @param acks          the producer's acks setting (checked against min.insync.replicas)
     * @param producerId    idempotent producer id, or -1 for a plain producer
     * @param producerEpoch producer epoch
     * @param baseSequence  sequence of the first record (ignored without a producer id)
     * @param records       the batch
     * @param timestamp     append time
     * @return the outcome; the records are committed once {@link #highWatermark()} passes them
     */
    public synchronized ProduceResult append(int targetBroker, Acks acks, long producerId, short producerEpoch,
                                             int baseSequence, List<KeyValue> records, long timestamp) {
        if (records.isEmpty()) {
            throw new IllegalArgumentException("a batch needs at least one record");
        }
        if (leader == NO_LEADER) {
            return ProduceResult.failed(id, ProduceError.LEADER_NOT_AVAILABLE, -1);
        }
        ReplicaLog log = logs.get(leader);
        if (targetBroker != ANY_BROKER && targetBroker != leader) {
            // Fencing by metadata: the old leader's address is refused, so a producer with a
            // stale view cannot write to a replica that is no longer authoritative.
            return ProduceResult.failed(id, ProduceError.NOT_LEADER_OR_FOLLOWER, log.highWatermark());
        }
        if (acks == Acks.ALL && isr.size() < minInsyncReplicas) {
            return ProduceResult.failed(id, ProduceError.NOT_ENOUGH_REPLICAS, log.highWatermark());
        }
        if (producerId >= 0) {
            switch (log.check(producerId, producerEpoch, baseSequence, records.size())) {
                case DUPLICATE -> {
                    return new ProduceResult(id, ProduceError.NONE, log.duplicateOffset(), records.size(), true,
                            log.highWatermark());
                }
                case OUT_OF_ORDER -> {
                    return ProduceResult.failed(id, ProduceError.OUT_OF_ORDER_SEQUENCE, log.highWatermark());
                }
                case FENCED -> {
                    return ProduceResult.failed(id, ProduceError.INVALID_PRODUCER_EPOCH, log.highWatermark());
                }
                case APPEND -> {
                    // fall through to the append below
                }
            }
        }
        long first = log.logEndOffset();
        for (int i = 0; i < records.size(); i++) {
            KeyValue kv = records.get(i);
            int seq = producerId >= 0 ? baseSequence + i : -1;
            log.append(new LogEntry(log.logEndOffset(), leaderEpoch, timestamp, kv.key(), kv.value(), producerId,
                    producerEpoch, seq, producerId >= 0 ? baseSequence : -1));
        }
        maybeAdvanceHighWatermark();
        return new ProduceResult(id, ProduceError.NONE, first, records.size(), false, log.highWatermark());
    }

    // ------------------------------------------------------------------ replication

    /**
     * One fetch by a follower: reconcile its log after a leader change, report its log end
     * offset to the leader (which may move the high watermark and the ISR), then copy what
     * the leader has beyond it.
     *
     * @param follower   broker id of a live follower
     * @param nowMs      current time
     * @param maxRecords most records copied in one fetch
     * @return records copied
     */
    public synchronized int followerFetch(int follower, long nowMs, int maxRecords) {
        if (leader == NO_LEADER || follower == leader || !logs.containsKey(follower)) {
            return 0;
        }
        ReplicaLog leaderLog = logs.get(leader);
        ReplicaLog log = logs.get(follower);
        if (followerEpoch.getOrDefault(follower, -1) != leaderEpoch) {
            truncateToDivergence(log, leaderLog);
            followerEpoch.put(follower, leaderEpoch);
        }
        long fetchOffset = log.logEndOffset();
        long leaderLeo = leaderLog.logEndOffset();
        followerFetchOffset.put(follower, fetchOffset);
        // Caught up means "reached the leader's log end as of this fetch, or as of the
        // previous one": under steady load a healthy follower is always a little behind.
        if (fetchOffset >= leaderLeo) {
            lastCaughtUpMs.put(follower, nowMs);
        } else if (fetchOffset >= lastFetchLeaderLeo.getOrDefault(follower, Long.MAX_VALUE)) {
            lastCaughtUpMs.put(follower, lastFetchMs.get(follower));
        }
        lastFetchLeaderLeo.put(follower, leaderLeo);
        lastFetchMs.put(follower, nowMs);
        if (!isr.contains(follower) && fetchOffset >= leaderLog.highWatermark()
                && fetchOffset >= leaderLog.endOffsetFor(leaderEpoch - 1).endOffset()) {
            isr.add(follower);
            isrExpands++;
        }
        maybeAdvanceHighWatermark();
        List<LogEntry> data = leaderLog.read(fetchOffset, Long.MAX_VALUE, maxRecords);
        data.forEach(log::append);
        log.highWatermark(Math.min(leaderLog.highWatermark(), log.logEndOffset()));
        return data.size();
    }

    /** KIP-101: ask the leader where our latest epoch ends and cut everything after it. */
    private static void truncateToDivergence(ReplicaLog follower, ReplicaLog leader) {
        int latest = follower.latestEpoch();
        if (latest < 0) {
            return;
        }
        ReplicaLog.EpochEnd onLeader = leader.endOffsetFor(latest);
        long target = onLeader.endOffset();
        if (onLeader.epoch() >= 0) {
            target = Math.min(target, follower.endOffsetFor(onLeader.epoch()).endOffset());
        }
        follower.truncateTo(Math.min(target, follower.logEndOffset()));
    }

    /**
     * Drops followers that have not caught up for longer than {@code replicaLagTimeMaxMs}.
     * Shrinking the ISR can move the high watermark forward: {@code acks=all} requests
     * that waited on a stalled follower complete now.
     *
     * @param nowMs current time
     * @return followers removed
     */
    public synchronized int maybeShrinkIsr(long nowMs) {
        if (leader == NO_LEADER) {
            return 0;
        }
        List<Integer> out = new ArrayList<>();
        for (int r : isr) {
            if (r != leader && nowMs - lastCaughtUpMs.getOrDefault(r, nowMs) > replicaLagTimeMaxMs) {
                out.add(r);
            }
        }
        out.forEach(isr::remove);
        isrShrinks += out.size();
        maybeAdvanceHighWatermark();
        return out.size();
    }

    private void maybeAdvanceHighWatermark() {
        ReplicaLog log = logs.get(leader);
        long min = log.logEndOffset();
        for (int r : isr) {
            if (r != leader) {
                min = Math.min(min, followerFetchOffset.getOrDefault(r, 0L));
            }
        }
        if (min > log.highWatermark()) {
            log.highWatermark(min);
        }
    }

    // ------------------------------------------------------------------ failures

    /**
     * The controller noticed that a broker died (its session expired).
     *
     * @param broker the dead broker
     * @param alive  which brokers are alive now
     * @param nowMs  current time
     */
    public synchronized void onBrokerFailure(int broker, IntPredicate alive, long nowMs) {
        if (!logs.containsKey(broker)) {
            return;
        }
        if (broker == leader) {
            electLeader(alive, nowMs);
        } else if (isr.remove(broker)) {
            isrShrinks++;
            if (leader != NO_LEADER) {
                maybeAdvanceHighWatermark();
            }
        }
    }

    /**
     * A broker came back. Its log is reconciled on its first fetch. If the partition was
     * offline and this broker may lead, it takes over.
     *
     * <p>A broker that lost its disk is no longer in sync, even if it was the last one that
     * was. Were it to lead, the other replicas would truncate to its empty log and lose the
     * committed records they still hold. So the partition stays offline unless unclean
     * election is on. The exceptions have nothing to save: a partition with a single
     * replica, and one that never had a record.
     *
     * @param broker   the broker
     * @param diskLost true when it comes back empty (machine replaced)
     * @param nowMs    current time
     */
    public synchronized void onBrokerRestart(int broker, boolean diskLost, long nowMs) {
        if (!logs.containsKey(broker)) {
            return;
        }
        if (diskLost) {
            boolean hadRecords = logs.get(broker).logEndOffset() > 0;
            logs.get(broker).clear();
            if (hadRecords && replicas.size() > 1 && isr.remove(broker)) {
                isrShrinks++;
            }
        }
        followerEpoch.put(broker, -1);
        if (leader == NO_LEADER) {
            if (isr.contains(broker)) {
                becomeLeader(broker, false, nowMs);
            } else if (uncleanLeaderElection) {
                isr.clear();
                isr.add(broker);
                becomeLeader(broker, true, nowMs);
            }
        }
    }

    private void electLeader(IntPredicate alive, long nowMs) {
        int old = leader;
        for (int r : replicas) {
            if (r != old && alive.test(r) && isr.contains(r)) {
                isr.remove(old);
                becomeLeader(r, false, nowMs);
                return;
            }
        }
        if (uncleanLeaderElection) {
            for (int r : replicas) {
                if (r != old && alive.test(r)) {
                    isr.clear();
                    isr.add(r);
                    becomeLeader(r, true, nowMs);
                    return;
                }
            }
        }
        // Offline. The ISR keeps the last leader: it holds every committed record, so it
        // is the one replica allowed to lead cleanly when it returns (with its disk).
        leader = NO_LEADER;
    }

    /**
     * Preferred leader election: give leadership back to the first replica once it is in
     * sync again, so leaders stay spread evenly over the brokers after a failure.
     *
     * @param alive which brokers are alive
     * @param nowMs current time
     * @return true when the leader changed
     */
    public synchronized boolean electPreferredLeader(IntPredicate alive, long nowMs) {
        int preferred = replicas.getFirst();
        if (leader == NO_LEADER || leader == preferred || !alive.test(preferred) || !isr.contains(preferred)) {
            return false;
        }
        becomeLeader(preferred, false, nowMs);
        return true;
    }

    private void becomeLeader(int broker, boolean unclean, long nowMs) {
        leader = broker;
        leaderEpoch++;
        elections++;
        if (unclean) {
            uncleanElections++;
        }
        followerEpoch.put(broker, leaderEpoch);
        resetFollowerTracking(nowMs);
        maybeAdvanceHighWatermark();
    }

    private void resetFollowerTracking(long nowMs) {
        followerFetchOffset.clear();
        lastFetchLeaderLeo.clear();
        lastFetchMs.clear();
        lastCaughtUpMs.clear();
        for (int r : replicas) {
            if (r != leader) {
                // Unknown until the follower fetches, so the HW waits for it.
                followerFetchOffset.put(r, 0L);
                lastCaughtUpMs.put(r, nowMs);
            }
        }
    }

    // ------------------------------------------------------------------ reads

    /**
     * A consumer read: only committed records (below the high watermark) are visible, so a
     * consumer never sees a record that a failover could take back.
     *
     * @param offset first offset
     * @param max    most records
     * @return committed records from {@code offset}
     * @throws PartitionUnavailableException when offline
     * @throws OffsetOutOfRangeException     when the offset is past the log end
     */
    public synchronized List<LogEntry> consumerFetch(long offset, int max) {
        if (leader == NO_LEADER) {
            throw new PartitionUnavailableException(id.toString());
        }
        if (max < 1) {
            throw new IllegalArgumentException("max must be >= 1");
        }
        ReplicaLog log = logs.get(leader);
        if (offset < 0 || offset > log.logEndOffset()) {
            throw new OffsetOutOfRangeException(offset, 0, log.highWatermark());
        }
        return log.read(offset, log.highWatermark(), max);
    }

    // ------------------------------------------------------------------ state

    /** @return topic and partition */
    public TopicPartition id() {
        return id;
    }

    /** @return the replica broker ids, preferred leader first */
    public List<Integer> replicas() {
        return replicas;
    }

    /** @return the leader's broker id, or {@link #NO_LEADER} */
    public synchronized int leader() {
        return leader;
    }

    /** @return bumped by every election */
    public synchronized int leaderEpoch() {
        return leaderEpoch;
    }

    /** @return the in-sync replica set, sorted */
    public synchronized List<Integer> isr() {
        return List.copyOf(isr);
    }

    /** @return the leader's high watermark (0 when offline) */
    public synchronized long highWatermark() {
        return leader == NO_LEADER ? 0 : logs.get(leader).highWatermark();
    }

    /** @return the leader's log end offset (0 when offline) */
    public synchronized long logEndOffset() {
        return leader == NO_LEADER ? 0 : logs.get(leader).logEndOffset();
    }

    /**
     * @param broker a replica
     * @return that broker's copy (read it, do not keep it across calls)
     */
    public synchronized ReplicaLog log(int broker) {
        ReplicaLog log = logs.get(broker);
        if (log == null) {
            throw new IllegalArgumentException("broker " + broker + " has no replica of " + id);
        }
        return log;
    }

    /** @return true when it has a leader but fewer in-sync replicas than replicas */
    public synchronized boolean underReplicated() {
        return leader != NO_LEADER && isr.size() < replicas.size();
    }

    /** @return true when no replica can lead */
    public synchronized boolean offline() {
        return leader == NO_LEADER;
    }

    /** @return min.insync.replicas */
    public int minInsyncReplicas() {
        return minInsyncReplicas;
    }

    /** @return elections so far, unclean ones included */
    public synchronized int elections() {
        return elections;
    }

    /** @return unclean elections so far (each one may have lost committed records) */
    public synchronized int uncleanElections() {
        return uncleanElections;
    }

    /** @return followers dropped from the ISR so far */
    public synchronized int isrShrinks() {
        return isrShrinks;
    }

    /** @return followers that rejoined the ISR so far */
    public synchronized int isrExpands() {
        return isrExpands;
    }

    /** @return a JSON-ready description (HTTP API and golden files) */
    public synchronized Map<String, Object> describe() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("partition", id.toString());
        m.put("replicas", replicas);
        m.put("leader", leader);
        m.put("leaderEpoch", leaderEpoch);
        m.put("isr", List.copyOf(isr));
        m.put("highWatermark", highWatermark());
        Map<String, Object> leo = new LinkedHashMap<>();
        logs.forEach((b, l) -> leo.put(String.valueOf(b), l.logEndOffset()));
        m.put("logEndOffsets", leo);
        m.put("underReplicated", underReplicated());
        m.put("offline", offline());
        return m;
    }
}
