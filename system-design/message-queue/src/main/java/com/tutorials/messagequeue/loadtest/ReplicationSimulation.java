package com.tutorials.messagequeue.loadtest;

import com.tutorials.messagequeue.log.Partitioner;
import com.tutorials.messagequeue.metrics.LatencyHistogram;
import com.tutorials.messagequeue.replication.Acks;
import com.tutorials.messagequeue.replication.KeyValue;
import com.tutorials.messagequeue.replication.LogEntry;
import com.tutorials.messagequeue.replication.ProduceError;
import com.tutorials.messagequeue.replication.ProduceResult;
import com.tutorials.messagequeue.replication.ReplicatedPartition;
import com.tutorials.messagequeue.replication.ReplicationCluster;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Random;

/**
 * A deterministic discrete-event simulation of producers writing to a three-broker
 * cluster, run on a virtual clock in microseconds. It drives the real
 * {@link ReplicationCluster} and {@link ReplicatedPartition} code; only the network,
 * the producer's timers and the broker pauses are modelled.
 *
 * <p>The workload: Poisson arrivals at {@code ratePerSec}, keys drawn from a Zipf
 * distribution (a few hot keys, so a few hot partitions), garbage-collection pauses on
 * random brokers, and one broker crash whose machine is replaced by an empty one later.
 * The producer batches what queued up while its 5 in-flight slots were busy, retries
 * with jittered exponential backoff, refreshes its metadata after an error and gives up
 * after the delivery timeout.
 *
 * <p>Reported per configuration: throughput (acknowledged records per second), error
 * rate (records the producer gave up on), records lost (acknowledged but missing from the
 * final committed log), duplicates, and p50/p95/p99 produce latency (from {@code send}
 * to the acknowledgement, retries and queueing included).
 *
 * @author Animesh Kumar Dubey
 */
public final class ReplicationSimulation {

    /**
     * One configuration under test.
     *
     * @param name              label in the table
     * @param replicationFactor copies per partition
     * @param acks              {@code acks=1} or {@code acks=all}
     * @param minInsyncReplicas {@code min.insync.replicas}
     * @param idempotent        producer id and sequence numbers on every batch
     */
    public record Config(String name, int replicationFactor, Acks acks, int minInsyncReplicas, boolean idempotent) {

        /** Validates the fields. */
        public Config {
            if (acks == Acks.NONE) {
                throw new IllegalArgumentException("the simulation measures acknowledged writes; use acks=1 or all");
            }
        }
    }

    /**
     * The modelled workload and faults (times in milliseconds of virtual time).
     *
     * @param ratePerSec       mean arrival rate
     * @param durationMs       how long producers send
     * @param brokers          brokers in the cluster
     * @param partitions       partitions of the topic
     * @param keys             distinct keys
     * @param zipfS            Zipf exponent of the key popularity (0 = uniform)
     * @param pausesPerSec     garbage-collection pauses per broker per second
     * @param pauseMinMs       shortest pause
     * @param pauseMaxMs       longest pause
     * @param crashBroker      broker that crashes
     * @param crashAtMs        when it crashes
     * @param detectMs         until the controller notices (broker session timeout)
     * @param restartAtMs      when an empty replacement starts
     * @param replicaLagMs     {@code replica.lag.time.max.ms}
     * @param seed             random seed
     */
    public record Workload(double ratePerSec, long durationMs, int brokers, int partitions, int keys, double zipfS,
                           double pausesPerSec, long pauseMinMs, long pauseMaxMs, int crashBroker, long crashAtMs,
                           long detectMs, long restartAtMs, long replicaLagMs, long seed) {

        /** @return the workload behind the README table and {@code load_test.json} */
        public static Workload standard() {
            return new Workload(5_000, 10_000, 3, 6, 1_000, 1.1, 0.3, 20, 160, 1, 4_000, 200, 7_000, 100, 42);
        }
    }

    /**
     * What one configuration achieved.
     *
     * @param config                 configuration name
     * @param sent                   records handed to the producer
     * @param acked                  records acknowledged
     * @param failed                 records the producer gave up on (delivery timeout)
     * @param lost                   acknowledged records missing from the final committed log
     * @param duplicates             extra copies in the final committed log
     * @param throughputPerSec       acknowledged records per second of sending
     * @param errorRate              failed / sent
     * @param p50Ms                  median produce latency
     * @param p95Ms                  95th percentile
     * @param p99Ms                  99th percentile
     * @param isrShrinks             followers dropped from an ISR
     * @param elections              leader elections (failover and preferred-leader moves)
     * @param underReplicatedSeconds partition-seconds spent under-replicated
     * @param hottestPartitionShare  share of records on the busiest partition (1/6 if even)
     */
    public record Result(String config, long sent, long acked, long failed, long lost, long duplicates,
                         double throughputPerSec, double errorRate, double p50Ms, double p95Ms, double p99Ms,
                         int isrShrinks, int elections, double underReplicatedSeconds, double hottestPartitionShare) {
    }

    /** @return the three configurations compared in the README */
    public static List<Config> configs() {
        return List.of(
                new Config("RF=1, acks=1", 1, Acks.LEADER, 1, false),
                new Config("RF=3, acks=1", 3, Acks.LEADER, 1, false),
                new Config("RF=3, acks=all, min.insync=2", 3, Acks.ALL, 2, true));
    }

    /** @return every configuration on the standard workload */
    public static List<Result> runAll() {
        return configs().stream().map(c -> new ReplicationSimulation(c, Workload.standard()).run()).toList();
    }

    // ------------------------------------------------------------------ model constants (microseconds)

    private static final long ONE_WAY_US = 250;
    private static final double ONE_WAY_JITTER_US = 100;
    private static final long FETCH_RTT_US = 1_000;
    private static final double FETCH_JITTER_US = 300;
    private static final long REQUEST_TIMEOUT_US = 300_000;
    private static final long DELIVERY_TIMEOUT_US = 2_000_000;
    private static final long RETRY_BACKOFF_US = 20_000;
    private static final long RETRY_BACKOFF_MAX_US = 200_000;
    private static final int MAX_IN_FLIGHT = 5;
    private static final int MAX_BATCH = 200;
    private static final long ISR_CHECK_US = 5_000;
    private static final long PREFERRED_LEADER_CHECK_US = 1_000_000;
    private static final long DRAIN_US = 3_000_000;
    private static final String TOPIC = "events";

    private record Event(long time, long seq, Runnable action) {
    }

    private static final class Msg {
        final int id;
        final String key;
        final int partition;
        final long enqueuedUs;
        boolean acked;
        boolean failed;

        Msg(int id, String key, int partition, long enqueuedUs) {
            this.id = id;
            this.key = key;
            this.partition = partition;
            this.enqueuedUs = enqueuedUs;
        }
    }

    private static final class Batch {
        final int partition;
        final List<Msg> msgs;
        final int baseSeq;
        final short epoch;
        int attempt;
        long notBeforeUs;
        boolean done;

        Batch(int partition, List<Msg> msgs, int baseSeq, short epoch) {
            this.partition = partition;
            this.msgs = msgs;
            this.baseSeq = baseSeq;
            this.epoch = epoch;
        }
    }

    private record Pending(Batch batch, int attempt, int broker, long lastOffset) {
    }

    private final Config config;
    private final Workload w;
    private final PriorityQueue<Event> events = new PriorityQueue<>(
            Comparator.comparingLong(Event::time).thenComparingLong(Event::seq));
    private long seq;
    private long now;
    private final Random workloadRng;
    private final Random netRng;
    private final ReplicationCluster cluster;
    private final List<ReplicatedPartition> partitions;
    private final boolean[] down;
    private final List<long[]>[] pauses;
    private final long[] toBroker;
    private final long[] toProducer;
    private final LatencyHistogram latency = new LatencyHistogram(1 << 20);
    private final List<Msg> msgs = new ArrayList<>();

    // Producer state per partition.
    private final List<Deque<Msg>> accumulator = new ArrayList<>();
    private final List<List<Batch>> retries = new ArrayList<>();
    private final int[] inFlight;
    private final int[] nextSeq;
    private final short[] producerEpoch;
    private final int[] cachedLeader;
    private final boolean[] dispatchScheduled;
    private final long producerId;
    private final List<List<Pending>> pending = new ArrayList<>();
    private double underReplicatedPartitionUs;

    /**
     * Prepares one run.
     *
     * @param config   configuration
     * @param workload workload and faults
     */
    @SuppressWarnings("unchecked")
    public ReplicationSimulation(Config config, Workload workload) {
        this.config = config;
        this.w = workload;
        this.workloadRng = new Random(workload.seed());
        this.netRng = new Random(workload.seed() * 31 + 7);
        this.cluster = new ReplicationCluster(workload.brokers(), () -> now / 1000);
        this.partitions = cluster.createTopic(TOPIC, workload.partitions(), config.replicationFactor(),
                config.minInsyncReplicas(), false, workload.replicaLagMs());
        int b = workload.brokers();
        int p = workload.partitions();
        this.down = new boolean[b];
        this.toBroker = new long[b];
        this.toProducer = new long[b];
        this.pauses = new List[b];
        // Pauses come from their own generator, so every configuration sees the same ones.
        Random pauseRng = new Random(workload.seed() * 17 + 3);
        for (int i = 0; i < b; i++) {
            pauses[i] = new ArrayList<>();
            double t = 0;
            while (true) {
                t += exp(pauseRng, 1e6 / workload.pausesPerSec());
                if (t >= (workload.durationMs() * 1000 + DRAIN_US)) {
                    break;
                }
                long len = (workload.pauseMinMs() + (long) (pauseRng.nextDouble()
                        * (workload.pauseMaxMs() - workload.pauseMinMs()))) * 1000;
                pauses[i].add(new long[] {(long) t, (long) t + len});
                t += len;
            }
        }
        this.inFlight = new int[p];
        this.nextSeq = new int[p];
        this.producerEpoch = new short[p];
        this.cachedLeader = new int[p];
        this.dispatchScheduled = new boolean[p];
        for (int i = 0; i < p; i++) {
            accumulator.add(new ArrayDeque<>());
            retries.add(new ArrayList<>());
            pending.add(new ArrayList<>());
            cachedLeader[i] = partitions.get(i).leader();
        }
        this.producerId = config.idempotent() ? cluster.initProducerId() : -1;
    }

    // ------------------------------------------------------------------ event loop

    private void at(long time, Runnable action) {
        events.add(new Event(Math.max(time, now), seq++, action));
    }

    /**
     * Runs the simulation to the end of the drain period.
     *
     * @return the measured result
     */
    public Result run() {
        double[] zipfCdf = zipfCdf(w.keys(), w.zipfS());
        long endSend = w.durationMs() * 1000;
        long end = endSend + DRAIN_US;
        // Arrivals are generated up front from the workload generator alone.
        double t = 0;
        while (true) {
            t += exp(workloadRng, 1e6 / w.ratePerSec());
            if (t >= endSend) {
                break;
            }
            int k = Arrays.binarySearch(zipfCdf, workloadRng.nextDouble());
            String key = "key-" + (k >= 0 ? k : -k - 1);
            Msg m = new Msg(msgs.size(), key, Partitioner.forKey(key, w.partitions()), (long) t);
            msgs.add(m);
            at(m.enqueuedUs, () -> {
                accumulator.get(m.partition).addLast(m);
                dispatch(m.partition);
            });
        }
        for (ReplicatedPartition p : partitions) {
            for (int r : p.replicas()) {
                at((long) (netRng.nextDouble() * FETCH_RTT_US), () -> fetchLoop(p, r));
            }
        }
        at(ISR_CHECK_US, this::isrCheck);
        at(PREFERRED_LEADER_CHECK_US, this::preferredLeaderCheck);
        at(w.crashAtMs() * 1000, () -> down[w.crashBroker()] = true);
        at((w.crashAtMs() + w.detectMs()) * 1000, () -> {
            cluster.crash(w.crashBroker());
            completeAllPending();
        });
        at(w.restartAtMs() * 1000, () -> {
            down[w.crashBroker()] = false;
            cluster.restart(w.crashBroker(), true);
        });
        while (!events.isEmpty() && events.peek().time() <= end) {
            Event e = events.poll();
            now = e.time();
            e.action().run();
        }
        return result();
    }

    // ------------------------------------------------------------------ producer

    private void dispatch(int p) {
        if (dispatchScheduled[p]) {
            return;
        }
        expireAccumulator(p);
        List<Batch> retry = retries.get(p);
        while (inFlight[p] < MAX_IN_FLIGHT) {
            Batch b;
            if (!retry.isEmpty()) {
                b = retry.getFirst();
                if (b.notBeforeUs > now) {
                    // Keep sequence order: nothing newer goes out before the oldest retry.
                    if (!dispatchScheduled[p]) {
                        dispatchScheduled[p] = true;
                        at(b.notBeforeUs, () -> {
                            dispatchScheduled[p] = false;
                            dispatch(p);
                        });
                    }
                    return;
                }
                retry.removeFirst();
            } else if (!accumulator.get(p).isEmpty()) {
                Deque<Msg> acc = accumulator.get(p);
                List<Msg> batch = new ArrayList<>();
                while (!acc.isEmpty() && batch.size() < MAX_BATCH) {
                    batch.add(acc.pollFirst());
                }
                b = new Batch(p, batch, config.idempotent() ? nextSeq[p] : -1, producerEpoch[p]);
                nextSeq[p] += batch.size();
            } else {
                return;
            }
            inFlight[p]++;
            send(b);
        }
    }

    private void expireAccumulator(int p) {
        Deque<Msg> acc = accumulator.get(p);
        while (!acc.isEmpty() && now - acc.peekFirst().enqueuedUs > DELIVERY_TIMEOUT_US) {
            acc.pollFirst().failed = true;
        }
    }

    private void send(Batch b) {
        int p = b.partition;
        if (cachedLeader[p] == ReplicatedPartition.NO_LEADER) {
            cachedLeader[p] = partitions.get(p).leader();
        }
        int leader = cachedLeader[p];
        b.attempt++;
        int attempt = b.attempt;
        if (leader == ReplicatedPartition.NO_LEADER) {
            failAttempt(b);
            return;
        }
        long arrive = fifo(toBroker, leader, now + oneWay());
        at(arrive, () -> onRequest(b, attempt, leader));
        at(now + REQUEST_TIMEOUT_US, () -> {
            if (!b.done && b.attempt == attempt && !inRetry(b)) {
                failAttempt(b);
            }
        });
    }

    private boolean inRetry(Batch b) {
        return retries.get(b.partition).contains(b);
    }

    private void onRequest(Batch b, int attempt, int broker) {
        if (down[broker]) {
            return;
        }
        long free = availableAt(broker, now);
        if (free > now) {
            at(free, () -> onRequest(b, attempt, broker));
            return;
        }
        ReplicatedPartition part = partitions.get(b.partition);
        List<KeyValue> kvs = b.msgs.stream().map(m -> new KeyValue(m.key, "m" + m.id)).toList();
        ProduceResult r = part.append(broker, config.acks(), producerId, b.epoch, b.baseSeq, kvs, now / 1000);
        if (r.ok() && config.acks() == Acks.ALL && r.lastOffset() >= part.highWatermark()) {
            pending.get(b.partition).add(new Pending(b, attempt, broker, r.lastOffset()));
            return;
        }
        respond(b, attempt, broker, r);
    }

    private void respond(Batch b, int attempt, int broker, ProduceResult r) {
        long arrive = fifo(toProducer, broker, now + oneWay());
        at(arrive, () -> onResponse(b, attempt, r));
    }

    private void onResponse(Batch b, int attempt, ProduceResult r) {
        if (b.done || b.attempt != attempt || inRetry(b)) {
            return;
        }
        if (r.ok()) {
            b.done = true;
            inFlight[b.partition]--;
            for (Msg m : b.msgs) {
                m.acked = true;
                latency.record(now - m.enqueuedUs);
            }
            dispatch(b.partition);
        } else {
            failAttempt(b);
        }
    }

    private void failAttempt(Batch b) {
        int p = b.partition;
        inFlight[p]--;
        cachedLeader[p] = partitions.get(p).leader(); // metadata refresh
        long oldest = b.msgs.getFirst().enqueuedUs;
        if (now - oldest > DELIVERY_TIMEOUT_US) {
            expire(b);
            if (config.idempotent()) {
                // A gap in the sequence would block the partition forever: give up on
                // everything queued for it and start a new producer epoch (KIP-360).
                for (Batch r : retries.get(p)) {
                    expire(r);
                }
                retries.get(p).clear();
                producerEpoch[p]++;
                nextSeq[p] = 0;
            }
            dispatch(p);
            return;
        }
        long backoff = Math.min(RETRY_BACKOFF_MAX_US, RETRY_BACKOFF_US << Math.min(b.attempt - 1, 10));
        b.notBeforeUs = now + (long) (backoff * (0.8 + 0.4 * netRng.nextDouble()));
        List<Batch> retry = retries.get(p);
        retry.add(b);
        retry.sort(Comparator.comparingInt((Batch x) -> x.msgs.getFirst().id));
        dispatch(p);
    }

    private void expire(Batch b) {
        b.done = true;
        for (Msg m : b.msgs) {
            m.failed = true;
        }
    }

    // ------------------------------------------------------------------ brokers

    private void fetchLoop(ReplicatedPartition p, int follower) {
        long next = now + FETCH_RTT_US + (long) exp(netRng, FETCH_JITTER_US);
        int leader = p.leader();
        if (down[follower]) {
            next = now + 10_000;
        } else if (availableAt(follower, now) > now) {
            next = availableAt(follower, now);
        } else if (leader != ReplicatedPartition.NO_LEADER && leader != follower && !down[leader]) {
            long leaderFree = availableAt(leader, now);
            if (leaderFree > now) {
                next = leaderFree;
            } else {
                p.followerFetch(follower, now / 1000, 10_000);
                completePending(p.id().partition());
            }
        }
        at(next, () -> fetchLoop(p, follower));
    }

    private void isrCheck() {
        for (ReplicatedPartition p : partitions) {
            int leader = p.leader();
            if (leader != ReplicatedPartition.NO_LEADER && !down[leader] && availableAt(leader, now) == now) {
                p.maybeShrinkIsr(now / 1000);
                completePending(p.id().partition());
            }
        }
        underReplicatedPartitionUs += (double) ISR_CHECK_US * cluster.underReplicatedPartitions();
        at(now + ISR_CHECK_US, this::isrCheck);
    }

    private void preferredLeaderCheck() {
        if (cluster.electPreferredLeaders() > 0) {
            completeAllPending();
        }
        at(now + PREFERRED_LEADER_CHECK_US, this::preferredLeaderCheck);
    }

    private void completeAllPending() {
        for (int p = 0; p < partitions.size(); p++) {
            completePending(p);
        }
    }

    /** Answers acks=all requests whose records the high watermark passed (or whose leader moved). */
    private void completePending(int p) {
        List<Pending> list = pending.get(p);
        if (list.isEmpty()) {
            return;
        }
        ReplicatedPartition part = partitions.get(p);
        long hw = part.highWatermark();
        int leader = part.leader();
        list.removeIf(x -> {
            if (down[x.broker()]) {
                return true; // the broker died holding it: the producer times out
            }
            if (x.broker() != leader) {
                respond(x.batch(), x.attempt(), x.broker(),
                        new ProduceResult(part.id(), ProduceError.NOT_LEADER_OR_FOLLOWER, -1, 0, false, hw));
                return true;
            }
            if (x.lastOffset() < hw) {
                respond(x.batch(), x.attempt(), x.broker(),
                        new ProduceResult(part.id(), ProduceError.NONE, x.lastOffset(), 1, false, hw));
                return true;
            }
            return false;
        });
    }

    private long availableAt(int broker, long t) {
        for (long[] pause : pauses[broker]) {
            if (pause[0] > t) {
                break;
            }
            if (t < pause[1]) {
                return pause[1];
            }
        }
        return t;
    }

    private long fifo(long[] lastArrival, int broker, long arrive) {
        long a = Math.max(arrive, lastArrival[broker] + 1);
        lastArrival[broker] = a;
        return a;
    }

    private long oneWay() {
        return ONE_WAY_US + (long) exp(netRng, ONE_WAY_JITTER_US);
    }

    private static double exp(Random rng, double mean) {
        return -mean * StrictMath.log(1 - rng.nextDouble());
    }

    private static double[] zipfCdf(int n, double s) {
        double[] cdf = new double[n];
        double sum = 0;
        for (int k = 0; k < n; k++) {
            sum += 1 / StrictMath.pow(k + 1, s);
            cdf[k] = sum;
        }
        for (int k = 0; k < n; k++) {
            cdf[k] /= sum;
        }
        return cdf;
    }

    // ------------------------------------------------------------------ result

    private Result result() {
        long sent = msgs.size();
        long acked = 0;
        long failed = 0;
        long[] perPartition = new long[partitions.size()];
        for (Msg m : msgs) {
            perPartition[m.partition]++;
            if (m.acked) {
                acked++;
            } else {
                failed++; // gave up, or still unanswered when the drain ended
            }
        }
        Map<String, Integer> copies = new HashMap<>();
        for (ReplicatedPartition p : partitions) {
            if (p.offline()) {
                continue;
            }
            List<LogEntry> committed = p.log(p.leader()).entries().subList(0, (int) p.highWatermark());
            for (LogEntry e : committed) {
                copies.merge(e.value(), 1, Integer::sum);
            }
        }
        long lost = msgs.stream().filter(m -> m.acked && !copies.containsKey("m" + m.id)).count();
        long duplicates = copies.values().stream().mapToLong(c -> c - 1).sum();
        int shrinks = partitions.stream().mapToInt(ReplicatedPartition::isrShrinks).sum();
        int elections = partitions.stream().mapToInt(ReplicatedPartition::elections).sum();
        long hottest = Arrays.stream(perPartition).max().orElse(0);
        return new Result(config.name(), sent, acked, failed, lost, duplicates,
                round(acked / (w.durationMs() / 1000.0), 1), round((double) failed / sent, 5),
                round(latency.percentileMicros(0.50) / 1000.0, 3), round(latency.percentileMicros(0.95) / 1000.0, 3),
                round(latency.percentileMicros(0.99) / 1000.0, 3), shrinks, elections,
                round(underReplicatedPartitionUs / 1e6, 3), round((double) hottest / sent, 4));
    }

    private static double round(double v, int digits) {
        double f = StrictMath.pow(10, digits);
        return Math.round(v * f) / f;
    }

    /**
     * A result as an ordered map (the golden file and the printed table use it).
     *
     * @param r a result
     * @return field name to value
     */
    public static Map<String, Object> toMap(Result r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("config", r.config());
        m.put("sent", r.sent());
        m.put("acked", r.acked());
        m.put("failed", r.failed());
        m.put("lost", r.lost());
        m.put("duplicates", r.duplicates());
        m.put("throughputPerSec", r.throughputPerSec());
        m.put("errorRate", r.errorRate());
        m.put("p50Ms", r.p50Ms());
        m.put("p95Ms", r.p95Ms());
        m.put("p99Ms", r.p99Ms());
        m.put("isrShrinks", r.isrShrinks());
        m.put("elections", r.elections());
        m.put("underReplicatedPartitionSeconds", r.underReplicatedSeconds());
        m.put("hottestPartitionShare", r.hottestPartitionShare());
        return m;
    }
}
