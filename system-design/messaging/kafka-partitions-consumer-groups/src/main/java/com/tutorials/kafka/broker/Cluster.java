package com.tutorials.kafka.broker;

import com.tutorials.kafka.core.Message;
import com.tutorials.kafka.core.TopicPartition;
import com.tutorials.kafka.log.LogConfig;
import com.tutorials.kafka.log.PartitionLog;
import com.tutorials.kafka.log.Record;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Consumer;

/**
 * The brokers, the controller and the replication protocol of a small Kafka-like cluster,
 * in one process.
 *
 * <ul>
 *   <li><b>Placement:</b> partition p of a topic with replication factor R lives on brokers
 *       {@code p, p+1, ..., p+R-1} (mod the broker count, ids from 1); the first is the
 *       preferred leader, so leaders spread evenly.</li>
 *   <li><b>Produce:</b> only the leader appends. acks=all is refused up front when the ISR is
 *       smaller than {@code min.insync.replicas}. An idempotent producer's batch is checked
 *       against the producer's last sequence number: a repeat is answered with its old offset,
 *       a gap is refused as out of order.</li>
 *   <li><b>Replication:</b> followers pull. A fetch tells the leader how far the follower got
 *       (its fetch offset), which is how the leader advances the high watermark to the
 *       smallest log end offset in the ISR; consumers only ever see records below it.</li>
 *   <li><b>ISR:</b> a follower that has not caught up for {@code replica.lag.time.max.ms} is
 *       removed; one that catches up to the high watermark is added back.</li>
 *   <li><b>Election:</b> when a leader dies the controller picks the first live replica in
 *       the ISR (clean). With none left it either keeps the partition offline or, with
 *       {@code unclean.leader.election.enable}, picks any live replica and loses whatever
 *       only the old ISR had. A replica that comes back truncates its log to where the history
 *       it shares with the new leader ends (leader-epoch truncation).</li>
 * </ul>
 * Every method takes {@code now} (microseconds) instead of reading a clock. Not thread-safe:
 * the HTTP server holds one lock, the simulation runs on one thread.
 *
 * @author Animesh Kumar Dubey
 */
public final class Cluster {

    /**
     * Cluster-wide settings.
     *
     * @param replicaLagMaxMicros    {@code replica.lag.time.max.ms}
     * @param uncleanLeaderElection  {@code unclean.leader.election.enable}
     * @param maxFetchRecords        records a follower copies per fetch
     */
    public record Config(long replicaLagMaxMicros, boolean uncleanLeaderElection, int maxFetchRecords) {

        /** @return 30 s lag limit (the Kafka default), clean elections only, 5,000 records per fetch */
        public static Config defaults() {
            return new Config(30_000_000L, false, 5_000);
        }

        /**
         * @param unclean allow unclean elections
         * @return a copy
         */
        public Config withUnclean(boolean unclean) {
            return new Config(replicaLagMaxMicros, unclean, maxFetchRecords);
        }

        /**
         * @param micros lag limit
         * @return a copy
         */
        public Config withLagMax(long micros) {
            return new Config(micros, uncleanLeaderElection, maxFetchRecords);
        }
    }

    /** A topic: its partitions and settings. */
    public record Topic(String name, int partitions, int replicationFactor, int minIsr, LogConfig logConfig) {
    }

    /** Ack status of an appended batch for acks=all. */
    public enum Commit {
        /** The high watermark passed the batch: committed. */
        COMMITTED,
        /** Not yet replicated to the whole ISR. */
        WAITING,
        /** The ISR shrank below min.insync.replicas after the append. */
        NOT_ENOUGH_REPLICAS_AFTER_APPEND,
        /** The leader changed since the append; the batch may have been truncated. */
        LEADER_CHANGED
    }

    /** Runs of sequence numbers kept per producer: five batches, each of which may be in two runs. */
    private static final int REMEMBERED_RUNS = 10;

    private final Config config;
    private final TreeMap<Integer, Boolean> alive = new TreeMap<>();
    private final Set<Integer> replicationPaused = new HashSet<>();
    private final Map<Integer, Map<TopicPartition, PartitionLog>> logs = new TreeMap<>();
    private final Map<String, Topic> topics = new TreeMap<>();
    private final Map<TopicPartition, PartitionState> partitions = new TreeMap<>();
    private Consumer<Map<String, Object>> events = e -> { };
    private long nextProducerId = 1000;

    private long recordsAppended;
    private long bytesAppended;
    private long leaderElections;
    private long uncleanElections;
    private long isrShrinks;
    private long isrExpands;
    private long truncatedRecords;

    /**
     * @param brokers number of brokers (ids 1..brokers)
     * @param config  settings
     */
    public Cluster(int brokers, Config config) {
        if (brokers < 1) {
            throw new IllegalArgumentException("need at least one broker");
        }
        this.config = config;
        for (int b = 1; b <= brokers; b++) {
            alive.put(b, true);
            logs.put(b, new TreeMap<>());
        }
    }

    /**
     * @param listener receives one map per cluster event (election, ISR change, truncation)
     */
    public void onEvent(Consumer<Map<String, Object>> listener) {
        this.events = listener;
    }

    private void event(String msg, Object... kv) {
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("msg", msg);
        for (int i = 0; i < kv.length; i += 2) {
            e.put((String) kv[i], kv[i + 1]);
        }
        events.accept(e);
    }

    /** @return the settings */
    public Config config() {
        return config;
    }

    // ------------------------------------------------------------------ topics

    /**
     * Creates a topic.
     *
     * @param name              topic name
     * @param partitionCount    partitions
     * @param replicationFactor replicas per partition (at most the broker count)
     * @param minIsr            min.insync.replicas
     * @param logConfig         log settings
     * @return the topic
     */
    public Topic createTopic(String name, int partitionCount, int replicationFactor, int minIsr, LogConfig logConfig) {
        if (topics.containsKey(name)) {
            throw new IllegalStateException("topic " + name + " exists");
        }
        if (!name.matches("[A-Za-z0-9._]{1,64}")) {
            throw new IllegalArgumentException("topic name: 1-64 letters, digits, '.' or '_'");
        }
        if (partitionCount < 1 || partitionCount > 1024) {
            throw new IllegalArgumentException("partitions must be 1 to 1024");
        }
        if (replicationFactor < 1 || replicationFactor > alive.size()) {
            throw new IllegalArgumentException("replication factor must be 1 to " + alive.size());
        }
        if (minIsr < 1 || minIsr > replicationFactor) {
            throw new IllegalArgumentException("min.insync.replicas must be 1 to the replication factor");
        }
        Topic t = new Topic(name, partitionCount, replicationFactor, minIsr, logConfig);
        topics.put(name, t);
        for (int p = 0; p < partitionCount; p++) {
            addPartition(t, p);
        }
        return t;
    }

    private void addPartition(Topic t, int p) {
        int n = alive.size();
        List<Integer> replicas = new ArrayList<>();
        for (int i = 0; i < t.replicationFactor(); i++) {
            replicas.add((p + i) % n + 1);
        }
        TopicPartition tp = new TopicPartition(t.name(), p);
        PartitionState ps = new PartitionState(tp, replicas, t.minIsr());
        for (int b : replicas) {
            logs.get(b).put(tp, new PartitionLog(t.logConfig()));
            ps.followerLeo.put(b, 0L);
        }
        ps.isr.removeIf(b -> !alive.get(b));
        if (!alive.get(ps.leader)) {
            ps.leader = ps.isr.isEmpty() ? -1 : firstLive(ps.replicas, ps.isr);
        }
        partitions.put(tp, ps);
    }

    /**
     * Adds partitions to a topic. Existing records stay where they are, so every key whose
     * {@code hash % partitions} changes now goes to a different partition than its history.
     *
     * @param name  topic
     * @param total new partition count (more than now)
     * @return the topic
     */
    public Topic addPartitions(String name, int total) {
        Topic t = topic(name);
        if (total <= t.partitions()) {
            throw new IllegalArgumentException("partitions can only grow (now " + t.partitions() + ")");
        }
        Topic grown = new Topic(t.name(), total, t.replicationFactor(), t.minIsr(), t.logConfig());
        topics.put(name, grown);
        for (int p = t.partitions(); p < total; p++) {
            addPartition(grown, p);
        }
        event("partitions added", "topic", name, "from", t.partitions(), "to", total);
        return grown;
    }

    /**
     * @param name topic name
     * @return the topic
     * @throws java.util.NoSuchElementException if there is none
     */
    public Topic topic(String name) {
        Topic t = topics.get(name);
        if (t == null) {
            throw new java.util.NoSuchElementException("no topic " + name);
        }
        return t;
    }

    /** @return topic names */
    public Collection<Topic> topics() {
        return topics.values();
    }

    /**
     * @param tp a partition
     * @return its state
     */
    public PartitionState state(TopicPartition tp) {
        PartitionState ps = partitions.get(tp);
        if (ps == null) {
            throw new java.util.NoSuchElementException("no partition " + tp);
        }
        return ps;
    }

    /** @return every partition's state, in topic and partition order */
    public Collection<PartitionState> partitions() {
        return partitions.values();
    }

    /**
     * @param broker broker id
     * @param tp     partition
     * @return that broker's replica log, or null
     */
    public PartitionLog log(int broker, TopicPartition tp) {
        return logs.get(broker).get(tp);
    }

    /**
     * @param tp partition
     * @return the leader's log
     */
    public PartitionLog leaderLog(TopicPartition tp) {
        PartitionState ps = state(tp);
        return ps.leader < 0 ? null : log(ps.leader, tp);
    }

    /**
     * @param tp partition
     * @return leader broker id, or -1
     */
    public int leaderOf(TopicPartition tp) {
        return state(tp).leader;
    }

    /** @return broker ids */
    public Set<Integer> brokers() {
        return alive.keySet();
    }

    /**
     * @param broker id
     * @return whether it is up
     */
    public boolean alive(int broker) {
        return alive.get(broker);
    }

    /** @return a new idempotent producer id */
    public long initProducerId() {
        return nextProducerId++;
    }

    // ------------------------------------------------------------------ produce

    /**
     * Appends a batch on the leader.
     *
     * @param broker     broker the request was sent to
     * @param tp         partition
     * @param batch      records
     * @param acks       acks setting (all is refused when the ISR is too small)
     * @param producerId idempotent producer id, or -1
     * @param firstSeq   sequence number of the first record, or -1
     * @param now        current time
     * @return the result
     */
    public ProduceResult produce(int broker, TopicPartition tp, List<Message> batch, Acks acks, long producerId,
                                 int firstSeq, long now) {
        PartitionState ps = partitions.get(tp);
        if (ps == null) {
            return ProduceResult.failed(Errors.UNKNOWN_TOPIC_OR_PARTITION);
        }
        if (!alive.get(broker)) {
            return ProduceResult.failed(Errors.REQUEST_TIMED_OUT);
        }
        if (ps.leader < 0) {
            return ProduceResult.failed(Errors.LEADER_NOT_AVAILABLE);
        }
        if (ps.leader != broker) {
            return ProduceResult.failed(Errors.NOT_LEADER_OR_FOLLOWER);
        }
        if (acks == Acks.ALL && ps.isr.size() < ps.minIsr) {
            return ProduceResult.failed(Errors.NOT_ENOUGH_REPLICAS);
        }
        int known = 0; // leading records of the batch that are in the log already
        if (producerId >= 0) {
            ArrayDeque<PartitionState.SeqRun> runs = ps.producers.get(producerId);
            int lastSeq = runs == null || runs.isEmpty() ? -1 : runs.peekLast().lastSeq();
            int batchLast = firstSeq + batch.size() - 1;
            // Sequence numbers are written without a gap, so all from the oldest one remembered to the
            // last one are in the log. They may lie in more than one run, see below.
            boolean remembered = lastSeq >= 0 && firstSeq >= runs.peekFirst().firstSeq();
            if (remembered && batchLast <= lastSeq) {
                return new ProduceResult(Errors.DUPLICATE_SEQUENCE, offsetOf(runs, firstSeq),
                        offsetOf(runs, batchLast), ps.leaderEpoch);
            }
            if (remembered && firstSeq <= lastSeq) {
                // A follower copies records, not whole batches, so one that became leader in the
                // middle of a copy holds the first part of this batch. Only the rest is written,
                // perhaps behind records of other producers: then the batch is in two runs.
                known = lastSeq - firstSeq + 1;
            } else if (firstSeq != lastSeq + 1) {
                return ProduceResult.failed(Errors.OUT_OF_ORDER_SEQUENCE);
            }
        }
        PartitionLog log = log(broker, tp);
        long next = log.logEndOffset();
        long base = known == 0 ? next : offsetOf(ps.producers.get(producerId), firstSeq);
        for (int i = known; i < batch.size(); i++) {
            Message m = batch.get(i);
            Record r = log.append(m.key(), m.value(), m.timestampMicros(), producerId,
                    producerId >= 0 ? firstSeq + i : -1, ps.leaderEpoch, now);
            bytesAppended += r.sizeBytes();
        }
        recordsAppended += batch.size() - known;
        if (producerId >= 0) {
            remember(ps, producerId, firstSeq + known, firstSeq + batch.size() - 1, next);
        }
        updateHighWatermark(ps);
        return new ProduceResult(Errors.NONE, base, log.logEndOffset() - 1, ps.leaderEpoch);
    }

    /** The offset of a remembered sequence number. */
    private static long offsetOf(ArrayDeque<PartitionState.SeqRun> runs, int seq) {
        long offset = -1;
        for (PartitionState.SeqRun run : runs) {
            if (seq >= run.firstSeq()) {
                offset = run.baseOffset() + Math.min(seq, run.lastSeq()) - run.firstSeq();
            }
        }
        return offset;
    }

    private static void remember(PartitionState ps, long producerId, int firstSeq, int lastSeq, long base) {
        ArrayDeque<PartitionState.SeqRun> runs = ps.producers.computeIfAbsent(producerId, k -> new ArrayDeque<>());
        PartitionState.SeqRun last = runs.peekLast();
        if (last != null && last.lastSeq() + 1 == firstSeq && last.baseOffset() + (firstSeq - last.firstSeq()) == base) {
            runs.pollLast();
            runs.addLast(new PartitionState.SeqRun(last.firstSeq(), lastSeq, last.baseOffset()));
        } else {
            runs.addLast(new PartitionState.SeqRun(firstSeq, lastSeq, base));
        }
        while (runs.size() > REMEMBERED_RUNS) {
            runs.pollFirst();
        }
    }

    /**
     * For acks=all: has the batch ending at {@code lastOffset}, appended in {@code epoch},
     * committed?
     *
     * @param tp         partition
     * @param lastOffset last offset of the batch
     * @param epoch      leader epoch it was appended in
     * @return the status
     */
    public Commit commitStatus(TopicPartition tp, long lastOffset, int epoch) {
        PartitionState ps = state(tp);
        if (ps.leaderEpoch != epoch) {
            return Commit.LEADER_CHANGED;
        }
        // Checked first: with an ISR of one the high watermark is just the leader's log end, so
        // it passes records that only one broker has.
        if (ps.isr.size() < ps.minIsr) {
            return Commit.NOT_ENOUGH_REPLICAS_AFTER_APPEND;
        }
        return ps.highWatermark > lastOffset ? Commit.COMMITTED : Commit.WAITING;
    }

    // ------------------------------------------------------------------ replication

    /**
     * Stops (or resumes) a broker's followers from fetching, as a slow disk or a network
     * problem between it and the leaders would. The broker stays up.
     *
     * @param broker id
     * @param paused true to stop fetching
     */
    public void pauseReplication(int broker, boolean paused) {
        if (paused) {
            replicationPaused.add(broker);
        } else {
            replicationPaused.remove(broker);
        }
    }

    /**
     * @param broker id
     * @return true if its followers are not fetching
     */
    public boolean replicationPaused(int broker) {
        return replicationPaused.contains(broker);
    }

    /**
     * One fetch by a follower from its leader: the leader learns the follower's position
     * (and may advance the high watermark or grow the ISR), then the follower copies what
     * it is missing.
     *
     * @param tp       partition
     * @param follower follower broker id
     * @param now      current time
     * @return records copied, or -1 if no fetch could happen
     */
    public int followerFetch(TopicPartition tp, int follower, long now) {
        PartitionState ps = state(tp);
        if (ps.leader < 0 || ps.leader == follower || !alive.get(ps.leader) || !alive.get(follower)
                || replicationPaused.contains(follower) || !ps.replicas.contains(follower)) {
            return -1;
        }
        PartitionLog lead = log(ps.leader, tp);
        PartitionLog f = log(follower, tp);
        if (f.logEndOffset() < lead.logStartOffset()) {
            f.resetTo(lead.logStartOffset());
        }
        long fetchOffset = f.logEndOffset();
        ps.followerLeo.put(follower, fetchOffset);
        Long prevLeo = ps.lastFetchLeaderLeo.get(follower);
        if (prevLeo != null && fetchOffset >= prevLeo) {
            ps.lastCaughtUp.merge(follower, ps.lastFetchTime.get(follower), Math::max);
        }
        if (fetchOffset >= lead.logEndOffset()) {
            ps.lastCaughtUp.put(follower, now);
        }
        ps.lastFetchLeaderLeo.put(follower, lead.logEndOffset());
        ps.lastFetchTime.put(follower, now);
        if (!ps.isr.contains(follower) && fetchOffset >= ps.highWatermark
                && fetchOffset >= ps.leaderStartOffset) {
            ps.isr.add(follower);
            isrExpands++;
            event("isr expanded", "partition", tp.toString(), "broker", follower, "isr", ps.isr());
        }
        updateHighWatermark(ps);
        List<Record> missing = lead.read(fetchOffset, config.maxFetchRecords(), lead.logEndOffset());
        for (Record r : missing) {
            f.appendReplica(r, now);
        }
        f.copyEpochs(lead);
        return missing.size();
    }

    /**
     * Lets every follower fetch until it has caught up. A fetch copies a limited number of
     * records, and the leader learns that the follower has them only from its next fetch, so
     * this goes on until a whole round copies nothing. The HTTP service calls this after each
     * produce; the simulation schedules {@link #followerFetch} itself.
     *
     * @param tp  partition
     * @param now current time
     */
    public void replicate(TopicPartition tp, long now) {
        PartitionState ps = state(tp);
        boolean copied = true;
        while (copied) {
            copied = false;
            for (int b : ps.replicas) {
                copied |= followerFetch(tp, b, now) > 0;
            }
        }
    }

    /**
     * Removes followers that have not caught up for {@code replica.lag.time.max.ms} from the
     * ISR of every partition.
     *
     * @param now current time
     * @return how many removals
     */
    public int checkIsr(long now) {
        int shrunk = 0;
        for (PartitionState ps : partitions.values()) {
            if (ps.leader < 0) {
                continue;
            }
            for (int b : new ArrayList<>(ps.isr)) {
                if (b == ps.leader) {
                    continue;
                }
                long caught = ps.lastCaughtUp.getOrDefault(b, 0L);
                long leaderLeo = log(ps.leader, ps.tp).logEndOffset();
                boolean behind = ps.followerLeo.getOrDefault(b, 0L) < leaderLeo;
                if (behind && now - caught > config.replicaLagMaxMicros()) {
                    ps.isr.remove(b);
                    isrShrinks++;
                    shrunk++;
                    event("isr shrunk", "partition", ps.tp.toString(), "broker", b, "isr", ps.isr(),
                            "reason", "lagging");
                    updateHighWatermark(ps);
                }
            }
        }
        return shrunk;
    }

    private void updateHighWatermark(PartitionState ps) {
        if (ps.leader < 0) {
            return;
        }
        long hw = log(ps.leader, ps.tp).logEndOffset();
        for (int b : ps.isr) {
            if (b != ps.leader) {
                hw = Math.min(hw, ps.followerLeo.getOrDefault(b, 0L));
            }
        }
        if (hw > ps.highWatermark) {
            ps.highWatermark = hw;
        }
    }

    // ------------------------------------------------------------------ failures

    /**
     * Stops a broker. Its partitions get a new leader (or go offline), and it leaves every ISR.
     *
     * @param broker id
     * @param now    current time
     */
    public void crashBroker(int broker, long now) {
        if (!alive.get(broker)) {
            throw new IllegalStateException("broker " + broker + " is already down");
        }
        alive.put(broker, false);
        event("broker down", "broker", broker);
        for (PartitionState ps : partitions.values()) {
            if (!ps.replicas.contains(broker)) {
                continue;
            }
            if (ps.leader == broker) {
                if (ps.isr.size() > 1) {
                    ps.isr.remove(broker);
                }
                elect(ps, now);
            } else if (ps.isr.remove(broker)) {
                isrShrinks++;
                event("isr shrunk", "partition", ps.tp.toString(), "broker", broker, "isr", ps.isr(),
                        "reason", "broker down");
                updateHighWatermark(ps);
            }
        }
    }

    /**
     * Restarts a broker: its replicas become followers (truncating any diverged tail) and
     * catch up; an offline partition whose last leader this was comes back online.
     *
     * @param broker id
     * @param now    current time
     */
    public void restartBroker(int broker, long now) {
        if (alive.get(broker)) {
            throw new IllegalStateException("broker " + broker + " is already up");
        }
        alive.put(broker, true);
        event("broker up", "broker", broker);
        for (PartitionState ps : partitions.values()) {
            if (!ps.replicas.contains(broker)) {
                continue;
            }
            if (ps.leader < 0) {
                if (ps.isr.contains(broker) || config.uncleanLeaderElection()) {
                    elect(ps, now);
                }
            } else {
                becomeFollower(ps, broker);
            }
        }
    }

    private void elect(PartitionState ps, long now) {
        int previous = ps.leader;
        int chosen = firstLive(ps.replicas, ps.isr);
        boolean unclean = false;
        if (chosen < 0 && config.uncleanLeaderElection()) {
            for (int b : ps.replicas) {
                if (alive.get(b)) {
                    chosen = b;
                    unclean = true;
                    break;
                }
            }
        }
        if (chosen < 0) {
            ps.leader = -1;
            event("partition offline", "partition", ps.tp.toString(), "lastIsr", ps.isr());
            return;
        }
        ps.leader = chosen;
        ps.leaderEpoch++;
        PartitionLog lead = log(chosen, ps.tp);
        ps.leaderStartOffset = lead.logEndOffset();
        if (unclean) {
            ps.isr.clear();
            ps.isr.add(chosen);
            uncleanElections++;
            ps.highWatermark = Math.min(ps.highWatermark, lead.logEndOffset());
        } else {
            ps.isr.removeIf(b -> !alive.get(b));
        }
        leaderElections++;
        for (int b : ps.replicas) {
            if (b != chosen) {
                ps.followerLeo.put(b, 0L);
                ps.lastFetchLeaderLeo.remove(b);
                ps.lastCaughtUp.put(b, now);
            }
        }
        rebuildProducerState(ps, lead);
        event("leader elected", "partition", ps.tp.toString(), "leader", chosen, "previous", previous,
                "epoch", ps.leaderEpoch, "unclean", unclean, "isr", ps.isr(), "leaderLogEnd", lead.logEndOffset(),
                "highWatermark", ps.highWatermark);
        for (int b : ps.replicas) {
            if (b != chosen && alive.get(b)) {
                becomeFollower(ps, b);
            }
        }
        updateHighWatermark(ps);
    }

    private int firstLive(List<Integer> replicas, Collection<Integer> among) {
        for (int b : replicas) {
            if (among.contains(b) && alive.get(b)) {
                return b;
            }
        }
        return -1;
    }

    /**
     * Leader-epoch truncation: drop the part of a replica's log the current leader does not have.
     * The two logs themselves are compared: the leader may never have seen an epoch in between.
     */
    private void becomeFollower(PartitionState ps, int broker) {
        PartitionLog f = log(broker, ps.tp);
        PartitionLog lead = log(ps.leader, ps.tp);
        long shared = f.sharedEnd(lead);
        List<Record> removed = f.truncateTo(shared);
        if (shared < f.logStartOffset()) {
            f.resetTo(lead.logStartOffset()); // nothing in common is left: copy the leader's log
        }
        if (!removed.isEmpty()) {
            truncatedRecords += removed.size();
            event("replica truncated", "partition", ps.tp.toString(), "broker", broker, "records", removed.size(),
                    "from", removed.get(0).offset(), "leaderEpoch", ps.leaderEpoch);
        }
    }

    private static void rebuildProducerState(PartitionState ps, PartitionLog lead) {
        ps.producers.clear();
        long from = lead.logStartOffset();
        while (from < lead.logEndOffset()) {
            List<Record> chunk = lead.read(from, 10_000, lead.logEndOffset());
            if (chunk.isEmpty()) {
                break;
            }
            for (Record r : chunk) {
                if (r.producerId() >= 0) {
                    remember(ps, r.producerId(), r.sequence(), r.sequence(), r.offset());
                }
            }
            from = chunk.get(chunk.size() - 1).offset() + 1;
        }
    }

    // ------------------------------------------------------------------ consumers

    /**
     * A consumer fetch: records from the leader, below the high watermark.
     *
     * @param tp     partition
     * @param offset first offset wanted
     * @param max    at most this many records
     * @return records (may be empty)
     * @throws IllegalStateException if the partition has no leader
     * @throws com.tutorials.kafka.log.OffsetOutOfRangeException if the offset is gone or not yet written
     */
    public List<Record> fetch(TopicPartition tp, long offset, int max) {
        PartitionState ps = state(tp);
        if (ps.leader < 0) {
            throw new IllegalStateException(tp + " has no leader");
        }
        return log(ps.leader, tp).read(offset, max, ps.highWatermark);
    }

    /**
     * Runs retention and compaction on every replica of every partition that has a leader, below
     * the high watermark only. A broker that is down does nothing: its log may still end in
     * records that it has to truncate.
     *
     * @param now current time
     * @return records removed, counting each replica
     */
    public long maintain(long now) {
        long removed = 0;
        for (PartitionState ps : partitions.values()) {
            for (int b : ps.replicas) {
                if (ps.leader < 0 || !alive.get(b)) {
                    continue;
                }
                PartitionLog l = log(b, ps.tp);
                if (l.config().compact()) {
                    PartitionLog.CompactionResult c = l.compact(now, ps.highWatermark);
                    removed += c.recordsBefore() - c.recordsAfter();
                } else {
                    removed += l.enforceRetention(now, ps.highWatermark).records();
                }
            }
        }
        return removed;
    }

    // ------------------------------------------------------------------ counters

    /** @return records appended by leaders */
    public long recordsAppended() {
        return recordsAppended;
    }

    /** @return bytes appended by leaders */
    public long bytesAppended() {
        return bytesAppended;
    }

    /** @return leader elections (clean and unclean) */
    public long leaderElections() {
        return leaderElections;
    }

    /** @return unclean leader elections */
    public long uncleanElections() {
        return uncleanElections;
    }

    /** @return ISR removals */
    public long isrShrinks() {
        return isrShrinks;
    }

    /** @return ISR additions */
    public long isrExpands() {
        return isrExpands;
    }

    /** @return records removed from diverged replicas */
    public long truncatedRecords() {
        return truncatedRecords;
    }

    /** @return partitions whose ISR is smaller than their replica list */
    public int underReplicated() {
        int n = 0;
        for (PartitionState ps : partitions.values()) {
            if (ps.leader >= 0 && ps.isr.size() < ps.replicas.size()) {
                n++;
            }
        }
        return n;
    }

    /** @return partitions with no leader */
    public int offline() {
        int n = 0;
        for (PartitionState ps : partitions.values()) {
            if (ps.leader < 0) {
                n++;
            }
        }
        return n;
    }
}
