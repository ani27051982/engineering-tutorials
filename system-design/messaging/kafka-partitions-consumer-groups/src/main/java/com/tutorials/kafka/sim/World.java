package com.tutorials.kafka.sim;

import com.tutorials.kafka.broker.Acks;
import com.tutorials.kafka.broker.Cluster;
import com.tutorials.kafka.broker.Errors;
import com.tutorials.kafka.broker.ProduceResult;
import com.tutorials.kafka.consumer.GroupCoordinator;
import com.tutorials.kafka.consumer.OffsetStore;
import com.tutorials.kafka.core.Message;
import com.tutorials.kafka.core.Scheduler;
import com.tutorials.kafka.core.TopicPartition;
import com.tutorials.kafka.core.Zipf;
import com.tutorials.kafka.log.LogConfig;
import com.tutorials.kafka.log.OffsetOutOfRangeException;
import com.tutorials.kafka.log.PartitionLog;
import com.tutorials.kafka.log.Record;
import com.tutorials.kafka.metrics.LatencyHistogram;
import com.tutorials.kafka.producer.Batch;
import com.tutorials.kafka.producer.ProduceRequest;
import com.tutorials.kafka.producer.Producer;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.TreeMap;

/**
 * A whole deployment on a virtual clock: producers, three brokers with replication, a
 * consumer group with its coordinator, and a modelled network and CPU. It drives the real
 * {@link Producer}, {@link Cluster} and {@link GroupCoordinator}; only time, the network
 * and per-request CPU are modelled.
 *
 * <ul>
 *   <li><b>Network:</b> a fixed one-way delay plus jitter, kept in order per connection.</li>
 *   <li><b>Brokers:</b> one request queue each; a produce request costs a fixed CPU time plus
 *       a cost per KB on the wire, and so does serving a follower's fetch. Utilization and
 *       queueing come from that.</li>
 *   <li><b>Replication:</b> each follower broker runs one long-polling fetcher per leader
 *       broker, as Kafka does; an empty fetch is answered after
 *       {@code replica.fetch.wait.max.ms}. acks=all requests wait in a purgatory until the
 *       high watermark passes their batches.</li>
 *   <li><b>A crashed broker</b> stops answering at once; the controller notices after
 *       {@code detectMicros} and elects new leaders. Producers see timeouts, then retry.</li>
 *   <li><b>Consumers</b> poll, process each record for {@code processingMicros}, commit, and
 *       heartbeat. Rebalance callbacks run between polls, as they do inside Kafka's
 *       {@code poll()}: a member busy with a batch rejoins only when the batch is done.</li>
 * </ul>
 * Every record carries its key's sequence number, so the consumers can count duplicates,
 * records out of order and records lost.
 *
 * @author Animesh Kumar Dubey
 */
public final class World {

    static final String TOPIC = "events";
    private static final String[] ACTIONS = {"view", "click", "add_to_cart", "search", "purchase"};

    private final Settings s;
    private final Scheduler sched = new Scheduler();
    private final Cluster cluster;
    private final OffsetStore offsetStore = new OffsetStore();
    private final GroupCoordinator coordinator;
    private final SplittableRandom rnd;
    private final Zipf zipf;
    private final Set<Integer> down = new HashSet<>();
    private final Map<Integer, Long> busyUntil = new HashMap<>();
    private long brokerBusyMicros;
    private long brokerDownMicros;
    private final Map<Integer, Long> downSince = new HashMap<>();
    private final Map<Long, Long> lastArrival = new HashMap<>();
    private final List<ProducerSim> producers = new ArrayList<>();
    private final List<ConsumerSim> consumers = new ArrayList<>();
    private final Map<String, ConsumerSim> byMember = new HashMap<>();
    private final Map<TopicPartition, List<Pending>> purgatory = new TreeMap<>();
    private final List<Fetcher> fetchers = new ArrayList<>();

    // workload bookkeeping
    private final Map<String, Integer> nextSeq = new HashMap<>();
    private final Map<String, BitSet> acked = new HashMap<>();
    private final Map<String, BitSet> processed = new HashMap<>();
    private final Map<String, Integer> maxSeqByRecordKey = new HashMap<>();
    private final Map<String, Integer> maxSeqByOriginalKey = new HashMap<>();
    private long outOfOrderOriginal;
    private final List<String> events = new ArrayList<>();
    private long saltCounter;
    private long produced;
    private long ackedCount;
    private long failed;
    private long consumed;
    private long duplicatesProcessed;
    private long pauseEpisodes;
    private long outOfOrder;
    private final LatencyHistogram produceLatency = new LatencyHistogram(1 << 20);
    private final LatencyHistogram e2eLatency = new LatencyHistogram(1 << 20);

    // lag and pauses
    private long maxLag;
    private long maxPartitionLag;
    private final List<long[]> lagSeries = new ArrayList<>();
    private final Map<TopicPartition, Long> unownedSince = new HashMap<>();
    private final Set<TopicPartition> everOwned = new HashSet<>();
    private double pausedMicros;
    private long maxPauseMicros;
    private final Map<TopicPartition, String> activeOwner = new HashMap<>();

    /**
     * @param settings what to run
     */
    public World(Settings settings) {
        this.s = settings;
        this.rnd = new SplittableRandom(settings.seed);
        this.zipf = new Zipf(settings.keys, settings.zipf);
        this.cluster = new Cluster(settings.brokers, new Cluster.Config(settings.replicaLagMaxMicros,
                settings.uncleanElection, 5_000));
        cluster.createTopic(TOPIC, settings.partitions, settings.replicationFactor, settings.minIsr,
                LogConfig.defaults());
        this.coordinator = new GroupCoordinator("analytics", settings.assignorInstance(), settings.protocol,
                settings.sessionTimeoutMicros, settings.rebalanceTimeoutMicros, this::topicPartitions, offsetStore);
        coordinator.onRound(this::roundCompleted);
        coordinator.initialRebalanceDelay(300_000);
        coordinator.onEvent(this::event);
        cluster.onEvent(this::event);
        for (int b : cluster.brokers()) {
            busyUntil.put(b, 0L);
        }
    }

    private void event(Map<String, Object> e) {
        StringBuilder b = new StringBuilder(String.format(java.util.Locale.ROOT, "%8.1f ms  %s", sched.now() / 1000.0,
                e.get("msg")));
        e.forEach((k, v) -> {
            if (!k.equals("msg") && !k.equals("group")) {
                b.append(' ').append(k).append('=').append(v);
            }
        });
        events.add(b.toString());
    }

    /** @return how many times a partition stopped being consumed and was later resumed */
    public long pauseEpisodes() {
        return pauseEpisodes;
    }

    /** @return cluster and group events with their virtual time, in order */
    public List<String> events() {
        return List.copyOf(events);
    }

    /**
     * Consumer lag per partition right now (call after {@link #run}).
     *
     * @return partition number to {high watermark, committed offset, lag}
     */
    public Map<Integer, long[]> lagByPartition() {
        Map<Integer, long[]> out = new TreeMap<>();
        for (var ps : cluster.partitions()) {
            long committed = Math.max(0, coordinator.committed(ps.tp()));
            out.put(ps.tp().partition(), new long[] {ps.highWatermark(), committed,
                Math.max(0, ps.highWatermark() - committed)});
        }
        return out;
    }

    private List<TopicPartition> topicPartitions() {
        List<TopicPartition> out = new ArrayList<>();
        for (int p = 0; p < cluster.topic(TOPIC).partitions(); p++) {
            out.add(new TopicPartition(TOPIC, p));
        }
        return out;
    }

    /** @return the cluster (for scenarios that inspect it after a run) */
    public Cluster cluster() {
        return cluster;
    }

    /** @return the group coordinator */
    public GroupCoordinator coordinator() {
        return coordinator;
    }

    private long net() {
        return s.netMicros + (s.netJitterMicros > 0 ? rnd.nextLong(s.netJitterMicros + 1) : 0);
    }

    // ================================================================== run

    /**
     * Runs the workload, then the drain period, and measures.
     *
     * @return the measurements
     */
    public Result run() {
        Producer.Metadata meta = new Producer.Metadata() {
            @Override
            public int partitions(String topic) {
                return cluster.topic(topic).partitions();
            }

            @Override
            public int leader(TopicPartition tp) {
                return cluster.leaderOf(tp);
            }
        };
        for (int i = 0; i < s.producers; i++) {
            ProducerSim ph = new ProducerSim(i);
            ph.producer = new Producer(s.producer, meta, cluster::initProducerId, s.seed * 31 + i, ph::completed);
            producers.add(ph);
        }
        sched.schedule(gap(s.ratePerSec), this::arrival);
        for (int f : cluster.brokers()) {
            for (int l : cluster.brokers()) {
                if (f != l) {
                    Fetcher fe = new Fetcher(f, l);
                    fetchers.add(fe);
                    issueFetch(fe);
                }
            }
        }
        for (int i = 0; i < s.consumers; i++) {
            startConsumer(new ConsumerSim(i));
        }
        for (Fault f : s.faults) {
            sched.at(f.atMicros(), () -> apply(f));
        }
        sched.schedule(100_000, this::housekeeping);
        sched.schedule(s.sampleMicros, this::sampleLag);
        long end = s.durationMicros + s.drainMicros;
        sched.runUntil(end);
        return result(end);
    }

    private long gap(double ratePerSec) {
        return Math.max(1, Math.round(-StrictMath.log(1 - rnd.nextDouble()) / ratePerSec * 1e6));
    }

    private void housekeeping() {
        if (cluster.checkIsr(sched.now()) > 0) {
            for (TopicPartition tp : new ArrayList<>(purgatory.keySet())) {
                checkPurgatory(tp);
            }
        }
        coordinator.expire(sched.now());
        sched.schedule(100_000, this::housekeeping);
    }

    private void apply(Fault f) {
        long now = sched.now();
        switch (f.kind()) {
            case CRASH_BROKER -> {
                down.add(f.target());
                downSince.put(f.target(), now);
                brokerBusyMicros -= underLoad(now, busyUntil.get(f.target())); // queued work it never did
                sched.schedule(s.detectMicros, () -> {
                    if (down.contains(f.target()) && cluster.alive(f.target())) {
                        cluster.crashBroker(f.target(), sched.now());
                        for (TopicPartition tp : new ArrayList<>(purgatory.keySet())) {
                            checkPurgatory(tp);
                        }
                        kickAll();
                    }
                });
            }
            case RESTART_BROKER -> {
                down.remove(f.target());
                brokerDownMicros += underLoad(downSince.remove(f.target()), now);
                busyUntil.put(f.target(), now);
                if (!cluster.alive(f.target())) {
                    cluster.restartBroker(f.target(), now);
                }
                for (Fetcher fe : fetchers) {
                    if (!fe.active && (fe.follower == f.target() || fe.leader == f.target())) {
                        issueFetch(fe);
                    }
                }
                kickAll();
            }
            case CRASH_CONSUMER -> {
                ConsumerSim c = consumers.get(f.target());
                c.alive = false;
                c.crashedAt = now;
                for (TopicPartition tp : c.owned) {
                    setActive(tp, null);
                }
            }
            case RESTART_CONSUMER -> {
                ConsumerSim old = consumers.get(f.target());
                ConsumerSim c = new ConsumerSim(f.target());
                c.incarnation = old.incarnation + 1;
                consumers.set(f.target(), c);
                startConsumer(c);
            }
            case ADD_CONSUMER -> startConsumer(new ConsumerSim(consumers.size()));
        }
    }

    // ================================================================== producers

    private final class ProducerSim {
        final int idx;
        Producer producer;
        Scheduler.Timer drainTimer;

        ProducerSim(int idx) {
            this.idx = idx;
        }

        void completed(Batch batch, ProduceResult result, long now) {
            List<Message> ms = batch.messages();
            if (result.written()) {
                for (Message m : ms) {
                    produceLatency.record(now - m.timestampMicros());
                    acked.computeIfAbsent(original(m.key()), k -> new BitSet()).set(seqOf(m.value()));
                }
                ackedCount += ms.size();
            } else {
                failed += ms.size();
            }
        }
    }

    /**
     * One record arrives. Each key is produced by one producer (hash of the key), as when a
     * user's events always come through the same service instance: per-key order is only
     * defined within one producer.
     */
    private void arrival() {
        long now = sched.now();
        String key;
        if (s.hotKeyShare > 0 && rnd.nextDouble() < s.hotKeyShare) {
            key = "user-0";
        } else {
            key = "user-" + (1 + zipf.next(rnd));
        }
        int seq = nextSeq.merge(key, 1, Integer::sum) - 1;
        String recordKey = key;
        if (s.salt > 1 && key.equals("user-0")) {
            recordKey = key + "#" + (saltCounter++ % s.salt);
        }
        ProducerSim ph = producers.get(Math.floorMod(key.hashCode(), producers.size()));
        String value = "{\"seq\":" + seq + ",\"user\":\"" + key + "\",\"action\":\""
                + ACTIONS[rnd.nextInt(ACTIONS.length)] + "\",\"page\":\"/p/" + rnd.nextInt(500) + "\"}";
        ph.producer.send(TOPIC, recordKey, value, null, now);
        produced++;
        kick(ph);
        long next = now + gap(s.ratePerSec);
        if (next < s.durationMicros) {
            sched.at(next, this::arrival);
        }
    }

    private void kickAll() {
        for (ProducerSim ph : producers) {
            kick(ph);
        }
    }

    private void kick(ProducerSim ph) {
        long now = sched.now();
        long t = ph.producer.nextReadyMicros(now);
        if (t == Long.MAX_VALUE) {
            return;
        }
        t = Math.max(t, now);
        if (ph.drainTimer != null && ph.drainTimer.pending()) {
            if (ph.drainTimer.at() <= t) {
                return;
            }
            ph.drainTimer.cancel();
        }
        ph.drainTimer = sched.at(t, () -> drain(ph));
    }

    private void drain(ProducerSim ph) {
        long now = sched.now();
        List<ProduceRequest> reqs = ph.producer.drain(now);
        for (ProduceRequest r : reqs) {
            send(ph, r);
        }
        long next = ph.producer.nextReadyMicros(now);
        if (next == Long.MAX_VALUE) {
            return;
        }
        if (next <= now) {
            // ready but blocked: in-flight limit (a response will kick) or no leader (poll metadata)
            ph.drainTimer = sched.schedule(5_000, () -> drain(ph));
        } else {
            ph.drainTimer = sched.at(next, () -> drain(ph));
        }
    }

    private void send(ProducerSim ph, ProduceRequest r) {
        long conn = ph.idx * 1_000L + r.broker();
        long arrive = Math.max(sched.now() + net(), lastArrival.getOrDefault(conn, 0L));
        lastArrival.put(conn, arrive);
        sched.at(arrive, () -> brokerReceive(ph, r));
        if (r.expectsResponse()) {
            sched.schedule(s.producer.requestTimeoutMicros(), () -> {
                ph.producer.onTimeout(r.id(), sched.now());
                kick(ph);
            });
        }
    }

    private long serve(int broker, long micros) {
        long start = Math.max(sched.now(), busyUntil.get(broker));
        busyUntil.put(broker, start + micros);
        brokerBusyMicros += underLoad(start, start + micros);
        return start + micros;
    }

    /** The part of a time span that falls into the period in which records arrive. */
    private long underLoad(long from, long to) {
        return Math.max(0, Math.min(to, s.durationMicros) - from);
    }

    private final class Pending {
        final ProducerSim ph;
        final ProduceRequest req;
        final int broker;
        final Map<Long, ProduceResult> results = new HashMap<>();
        final Map<Long, ProduceResult> waiting = new LinkedHashMap<>();
        final Map<Long, TopicPartition> waitingTp = new HashMap<>();
        boolean done;
        boolean leaderLost;

        Pending(ProducerSim ph, ProduceRequest req) {
            this.ph = ph;
            this.req = req;
            this.broker = req.broker();
        }
    }

    private void brokerReceive(ProducerSim ph, ProduceRequest r) {
        if (down.contains(r.broker())) {
            return;
        }
        long cost = s.brokerRequestMicros + Math.round(s.brokerMicrosPerKb * r.wireBytes() / 1024.0);
        sched.at(serve(r.broker(), cost), () -> brokerHandle(ph, r));
    }

    private void brokerHandle(ProducerSim ph, ProduceRequest r) {
        int b = r.broker();
        if (down.contains(b)) {
            return;
        }
        long now = sched.now();
        Pending pd = new Pending(ph, r);
        Acks acks = s.producer.acks();
        for (Batch batch : r.batches()) {
            ProduceResult res = cluster.produce(b, batch.tp(), batch.messages(), acks, batch.producerId(),
                    batch.firstSeq(), now);
            if (acks == Acks.ALL && res.written()) {
                Cluster.Commit c = cluster.commitStatus(batch.tp(), res.lastOffset(), res.leaderEpoch());
                if (c == Cluster.Commit.COMMITTED) {
                    pd.results.put(batch.id(), res);
                } else if (c == Cluster.Commit.NOT_ENOUGH_REPLICAS_AFTER_APPEND) {
                    pd.results.put(batch.id(), ProduceResult.failed(Errors.NOT_ENOUGH_REPLICAS_AFTER_APPEND));
                } else {
                    pd.waiting.put(batch.id(), res);
                    pd.waitingTp.put(batch.id(), batch.tp());
                }
            } else {
                pd.results.put(batch.id(), res);
            }
        }
        wake(b);
        if (!r.expectsResponse()) {
            return;
        }
        if (pd.waiting.isEmpty()) {
            respond(pd);
        } else {
            for (TopicPartition tp : new java.util.TreeSet<>(pd.waitingTp.values())) {
                purgatory.computeIfAbsent(tp, k -> new ArrayList<>()).add(pd);
            }
        }
    }

    private void checkPurgatory(TopicPartition tp) {
        List<Pending> list = purgatory.get(tp);
        if (list == null) {
            return;
        }
        for (Pending pd : new ArrayList<>(list)) {
            if (pd.done) {
                list.remove(pd);
                continue;
            }
            boolean stillWaitingHere = false;
            for (Map.Entry<Long, ProduceResult> e : new ArrayList<>(pd.waiting.entrySet())) {
                if (!pd.waitingTp.get(e.getKey()).equals(tp)) {
                    continue;
                }
                ProduceResult res = e.getValue();
                Cluster.Commit c = cluster.commitStatus(tp, res.lastOffset(), res.leaderEpoch());
                switch (c) {
                    case COMMITTED -> pd.results.put(e.getKey(), res);
                    case NOT_ENOUGH_REPLICAS_AFTER_APPEND ->
                            pd.results.put(e.getKey(), ProduceResult.failed(Errors.NOT_ENOUGH_REPLICAS_AFTER_APPEND));
                    case LEADER_CHANGED -> pd.leaderLost = true; // the old leader never answers: a timeout
                    case WAITING -> stillWaitingHere = true;
                }
                if (c != Cluster.Commit.WAITING) {
                    pd.waiting.remove(e.getKey());
                }
            }
            if (pd.waiting.isEmpty()) {
                pd.done = true;
                list.remove(pd);
                if (!pd.leaderLost) {
                    respond(pd);
                }
            } else if (!stillWaitingHere) {
                list.remove(pd);
            }
        }
        if (list.isEmpty()) {
            purgatory.remove(tp);
        }
    }

    private void respond(Pending pd) {
        if (down.contains(pd.broker)) {
            return;
        }
        sched.schedule(net(), () -> {
            pd.ph.producer.onResponse(pd.req.id(), pd.results, sched.now());
            kick(pd.ph);
        });
    }

    // ================================================================== replication

    private final class Fetcher {
        final int follower;
        final int leader;
        boolean active;
        boolean parked;
        Scheduler.Timer parkTimer;

        Fetcher(int follower, int leader) {
            this.follower = follower;
            this.leader = leader;
        }
    }

    private List<TopicPartition> fetchedBy(Fetcher f) {
        List<TopicPartition> out = new ArrayList<>();
        for (var ps : cluster.partitions()) {
            if (ps.leader() == f.leader && ps.replicas().contains(f.follower)) {
                out.add(ps.tp());
            }
        }
        return out;
    }

    private void issueFetch(Fetcher f) {
        if (down.contains(f.follower)) {
            f.active = false;
            return;
        }
        f.active = true;
        sched.schedule(net(), () -> fetchArrives(f));
    }

    private void fetchArrives(Fetcher f) {
        if (down.contains(f.leader) || down.contains(f.follower)) {
            f.active = false;
            return;
        }
        if (hasData(f)) {
            serveFetch(f);
        } else {
            f.parked = true;
            f.parkTimer = sched.schedule(s.replicaFetchWaitMicros, () -> {
                f.parked = false;
                serveFetch(f);
            });
        }
    }

    private boolean hasData(Fetcher f) {
        if (cluster.replicationPaused(f.follower)) {
            return false;
        }
        for (TopicPartition tp : fetchedBy(f)) {
            if (cluster.log(f.leader, tp).logEndOffset() > cluster.log(f.follower, tp).logEndOffset()) {
                return true;
            }
        }
        return false;
    }

    private void wake(int leader) {
        for (Fetcher f : fetchers) {
            if (f.leader == leader && f.parked) {
                f.parked = false;
                f.parkTimer.cancel();
                serveFetch(f);
            }
        }
    }

    private void serveFetch(Fetcher f) {
        if (down.contains(f.leader)) {
            f.active = false;
            return;
        }
        long records = 0;
        for (TopicPartition tp : fetchedBy(f)) {
            records += Math.max(0, cluster.log(f.leader, tp).logEndOffset() - cluster.log(f.follower, tp).logEndOffset());
        }
        double kb = records * avgWireBytesPerRecord() / 1024.0;
        long done = serve(f.leader, s.brokerFetchMicros + Math.round(s.brokerMicrosPerKb * kb));
        sched.at(done + net(), () -> fetchResponse(f));
    }

    private double avgWireBytesPerRecord() {
        long sent = 0;
        long bytes = 0;
        for (ProducerSim ph : producers) {
            sent += ph.producer.recordsSent();
            bytes += ph.producer.bytesSent();
        }
        return sent == 0 ? 100 : (double) bytes / sent;
    }

    private void fetchResponse(Fetcher f) {
        if (down.contains(f.follower)) {
            f.active = false;
            return;
        }
        if (!down.contains(f.leader)) {
            long now = sched.now();
            for (TopicPartition tp : fetchedBy(f)) {
                cluster.followerFetch(tp, f.follower, now);
                checkPurgatory(tp);
            }
        }
        issueFetch(f);
    }

    // ================================================================== consumers

    private final class ConsumerSim {
        final int idx;
        int incarnation;
        String memberId;
        boolean alive = true;
        long crashedAt = Long.MAX_VALUE;
        boolean busy;
        boolean needsRejoin;
        List<TopicPartition> pendingAssignment;
        List<TopicPartition> owned = new ArrayList<>();
        final Map<TopicPartition, Long> position = new HashMap<>();
        Scheduler.Timer pollTimer;
        int rotate;

        ConsumerSim(int idx) {
            this.idx = idx;
        }
    }

    private void startConsumer(ConsumerSim c) {
        c.memberId = "c" + c.idx + (c.incarnation == 0 ? "" : "-" + c.incarnation);
        if (c.idx < consumers.size()) {
            consumers.set(c.idx, c);
        } else {
            consumers.add(c);
        }
        byMember.put(c.memberId, c);
        join(c, List.of());
        // Real consumers start at different moments, so their heartbeats are out of phase.
        java.util.SplittableRandom phase = new java.util.SplittableRandom(s.seed * 31 + c.idx * 1_000L + c.incarnation);
        long first = (long) (s.heartbeatMicros * (0.2 + 0.8 * phase.nextDouble()));
        sched.schedule(first, () -> heartbeat(c));
    }

    private void join(ConsumerSim c, List<TopicPartition> owned) {
        List<TopicPartition> copy = List.copyOf(owned);
        sched.schedule(net(), () -> {
            if (c.alive) {
                coordinator.join(c.memberId, copy, sched.now());
            }
        });
    }

    private void heartbeat(ConsumerSim c) {
        if (!c.alive) {
            return;
        }
        GroupCoordinator.Heartbeat h = coordinator.heartbeat(c.memberId, sched.now());
        if (h == GroupCoordinator.Heartbeat.REBALANCE_IN_PROGRESS && !c.needsRejoin) {
            c.needsRejoin = true;
            if (!c.busy) {
                rejoin(c);
            }
        } else if (h == GroupCoordinator.Heartbeat.UNKNOWN_MEMBER) {
            for (TopicPartition tp : c.owned) {
                setActive(tp, null);
            }
            c.owned = new ArrayList<>();
            c.position.clear();
            c.needsRejoin = false;
            join(c, List.of());
        }
        sched.schedule(s.heartbeatMicros, () -> heartbeat(c));
    }

    private void rejoin(ConsumerSim c) {
        c.needsRejoin = false;
        if (s.protocol == GroupCoordinator.Protocol.EAGER) {
            commitPositions(c, c.owned);
            for (TopicPartition tp : c.owned) {
                setActive(tp, null);
            }
            c.owned = new ArrayList<>();
            join(c, List.of());
        } else {
            join(c, c.owned);
        }
    }

    private void roundCompleted(GroupCoordinator.Round round) {
        for (Map.Entry<String, List<TopicPartition>> e : round.assignments().entrySet()) {
            ConsumerSim c = byMember.get(e.getKey());
            if (c == null) {
                continue;
            }
            List<TopicPartition> assignment = e.getValue();
            sched.schedule(net(), () -> {
                if (!c.alive || consumers.get(c.idx) != c) {
                    return;
                }
                c.pendingAssignment = assignment;
                if (!c.busy) {
                    applyAssignment(c);
                }
            });
        }
    }

    private void applyAssignment(ConsumerSim c) {
        List<TopicPartition> assignment = c.pendingAssignment;
        c.pendingAssignment = null;
        long now = sched.now();
        List<TopicPartition> revoked = new ArrayList<>();
        for (TopicPartition tp : c.owned) {
            if (!assignment.contains(tp)) {
                revoked.add(tp);
            }
        }
        commitPositions(c, revoked);
        for (TopicPartition tp : revoked) {
            c.owned.remove(tp);
            c.position.remove(tp);
            setActive(tp, null);
        }
        for (TopicPartition tp : assignment) {
            if (!c.owned.contains(tp)) {
                c.owned.add(tp);
                long committed = coordinator.committed(tp);
                c.position.put(tp, committed >= 0 ? committed : cluster.state(tp).leader() < 0 ? 0
                        : cluster.leaderLog(tp).logStartOffset());
                setActive(tp, c.memberId);
            }
        }
        coordinator.owned(c.memberId, c.owned);
        if (s.protocol == GroupCoordinator.Protocol.COOPERATIVE && !revoked.isEmpty()) {
            join(c, c.owned);
        }
        if (c.pollTimer == null || !c.pollTimer.pending()) {
            c.pollTimer = sched.at(now, () -> poll(c));
        }
    }

    private void commitPositions(ConsumerSim c, List<TopicPartition> tps) {
        Map<TopicPartition, Long> commits = new TreeMap<>();
        for (TopicPartition tp : tps) {
            Long p = c.position.get(tp);
            if (p != null) {
                commits.put(tp, p);
            }
        }
        if (!commits.isEmpty()) {
            coordinator.commit(c.memberId, commits, sched.now());
        }
    }

    private void poll(ConsumerSim c) {
        if (!c.alive || c.busy || consumers.get(c.idx) != c) {
            return;
        }
        if (c.pendingAssignment != null) {
            applyAssignment(c);
        }
        if (c.needsRejoin) {
            rejoin(c);
        }
        long now = sched.now();
        List<Record> batch = new ArrayList<>();
        Map<TopicPartition, Long> newPos = new HashMap<>();
        int n = c.owned.size();
        for (int i = 0; i < n && batch.size() < s.maxPollRecords; i++) {
            TopicPartition tp = c.owned.get((c.rotate + i) % n);
            if (cluster.leaderOf(tp) < 0 || down.contains(cluster.leaderOf(tp))) {
                continue;
            }
            long pos = c.position.get(tp);
            List<Record> got;
            try {
                got = cluster.fetch(tp, pos, s.maxPollRecords - batch.size());
            } catch (OffsetOutOfRangeException e) {
                c.position.put(tp, e.logStart());
                continue;
            }
            if (!got.isEmpty()) {
                batch.addAll(got);
                newPos.put(tp, got.get(got.size() - 1).offset() + 1);
            }
        }
        c.rotate++;
        if (batch.isEmpty()) {
            c.pollTimer = sched.schedule(s.idlePollMicros, () -> poll(c));
            return;
        }
        c.busy = true;
        c.position.putAll(newPos);
        if (s.commitBeforeProcessing) {
            commitPositions(c, new ArrayList<>(newPos.keySet()));
        }
        long start = now + 2 * s.netMicros;
        long end = start + batch.size() * s.processingMicros;
        int incarnation = c.incarnation;
        sched.at(end, () -> batchDone(c, batch, start, incarnation, newPos));
    }

    private void batchDone(ConsumerSim c, List<Record> batch, long start, int incarnation,
                           Map<TopicPartition, Long> positions) {
        long cutoff = c.alive ? Long.MAX_VALUE : c.crashedAt;
        for (int i = 0; i < batch.size(); i++) {
            long doneAt = start + (i + 1) * s.processingMicros;
            if (doneAt > cutoff) {
                break;
            }
            deliver(batch.get(i), doneAt);
        }
        if (!c.alive || consumers.get(c.idx) != c || c.incarnation != incarnation) {
            return;
        }
        c.busy = false;
        if (!s.commitBeforeProcessing) {
            List<TopicPartition> stillMine = new ArrayList<>();
            for (TopicPartition tp : positions.keySet()) {
                if (c.owned.contains(tp)) {
                    stillMine.add(tp);
                }
            }
            commitPositions(c, stillMine);
        }
        poll(c);
    }

    private void deliver(Record r, long doneAt) {
        e2eLatency.record(doneAt - r.timestampMicros());
        String orig = original(r.key());
        int seq = seqOf(r.value());
        BitSet seen = processed.computeIfAbsent(orig, k -> new BitSet());
        if (seen.get(seq)) {
            duplicatesProcessed++;
            return;
        }
        seen.set(seq);
        consumed++;
        Integer max = maxSeqByRecordKey.get(r.key());
        if (max != null && seq < max) {
            outOfOrder++;
        }
        if (max == null || seq > max) {
            maxSeqByRecordKey.put(r.key(), seq);
        }
        Integer maxOrig = maxSeqByOriginalKey.get(orig);
        if (maxOrig != null && seq < maxOrig) {
            outOfOrderOriginal++;
        }
        if (maxOrig == null || seq > maxOrig) {
            maxSeqByOriginalKey.put(orig, seq);
        }
    }

    // ================================================================== lag and pauses

    private void setActive(TopicPartition tp, String member) {
        long now = sched.now();
        String before = activeOwner.get(tp);
        if (member != null) {
            activeOwner.put(tp, member);
            everOwned.add(tp);
            Long since = unownedSince.remove(tp);
            if (since != null) {
                pauseEpisodes++;
                long d = now - since;
                pausedMicros += d;
                maxPauseMicros = Math.max(maxPauseMicros, d);
            }
        } else if (before != null) {
            activeOwner.remove(tp);
            unownedSince.put(tp, now);
        }
    }

    private void sampleLag() {
        long now = sched.now();
        long total = 0;
        long biggest = 0;
        for (var ps : cluster.partitions()) {
            long committed = Math.max(0, coordinator.committed(ps.tp()));
            long lag = Math.max(0, ps.highWatermark() - committed);
            total += lag;
            biggest = Math.max(biggest, lag);
        }
        maxLag = Math.max(maxLag, total);
        maxPartitionLag = Math.max(maxPartitionLag, biggest);
        if (now % 1_000_000 == 0) {
            lagSeries.add(new long[] {now / 1_000_000, total, biggest});
        }
        sched.schedule(s.sampleMicros, this::sampleLag);
    }

    private long totalLag() {
        long total = 0;
        for (var ps : cluster.partitions()) {
            total += Math.max(0, ps.highWatermark() - Math.max(0, coordinator.committed(ps.tp())));
        }
        return total;
    }

    // ================================================================== results

    private Result result(long end) {
        for (Map.Entry<TopicPartition, Long> e : unownedSince.entrySet()) {
            long d = end - e.getValue();
            pausedMicros += d;
            maxPauseMicros = Math.max(maxPauseMicros, d);
        }
        long logDuplicates = 0;
        long hottest = 0;
        long total = 0;
        Map<String, BitSet> inLog = new HashMap<>();
        for (var ps : cluster.partitions()) {
            PartitionLog log = cluster.leaderLog(ps.tp());
            if (log == null) {
                continue;
            }
            long n = 0;
            long from = log.logStartOffset();
            while (from < log.logEndOffset()) {
                List<Record> chunk = log.read(from, 50_000, log.logEndOffset());
                if (chunk.isEmpty()) {
                    break;
                }
                for (Record r : chunk) {
                    BitSet b = inLog.computeIfAbsent(original(r.key()), k -> new BitSet());
                    int seq = seqOf(r.value());
                    if (b.get(seq)) {
                        logDuplicates++;
                    }
                    b.set(seq);
                    n++;
                }
                from = chunk.get(chunk.size() - 1).offset() + 1;
            }
            hottest = Math.max(hottest, n);
            total += n;
        }
        long lost = 0;
        long backlog = 0;
        for (Map.Entry<String, BitSet> e : acked.entrySet()) {
            BitSet missing = (BitSet) e.getValue().clone();
            BitSet logged = inLog.get(e.getKey());
            if (logged != null) {
                missing.andNot(logged);
            }
            lost += missing.cardinality();
            BitSet unprocessed = (BitSet) e.getValue().clone();
            BitSet seen = processed.get(e.getKey());
            if (seen != null) {
                unprocessed.andNot(seen);
            }
            backlog += unprocessed.cardinality();
        }
        backlog -= lost;
        long requests = 0;
        long batches = 0;
        long sent = 0;
        long wire = 0;
        long raw = 0;
        long retries = 0;
        for (ProducerSim ph : producers) {
            requests += ph.producer.requestsSent();
            batches += ph.producer.batchesSent();
            sent += ph.producer.recordsSent();
            wire += ph.producer.bytesSent();
            raw += ph.producer.uncompressedBytes();
            retries += ph.producer.retries();
        }
        for (long since : downSince.values()) {
            brokerDownMicros += underLoad(since, end);
        }
        double brokerUpMicros = s.durationMicros * (double) s.brokers - brokerDownMicros;
        double seconds = s.durationMicros / 1e6;
        return new Result(s.name, produced, ackedCount, failed, ms(produceLatency, 0.5), ms(produceLatency, 0.95),
                ms(produceLatency, 0.99), ms(e2eLatency, 0.5), ms(e2eLatency, 0.95), ms(e2eLatency, 0.99), consumed,
                duplicatesProcessed, outOfOrder, outOfOrderOriginal, lost, backlog, logDuplicates, requests, round2((double) sent / batches),
                round3((double) wire / raw), round2(wire / seconds / 1e6),
                round3(brokerBusyMicros / brokerUpMicros), maxLag, maxPartitionLag, totalLag(),
                round3(total == 0 ? 0 : (double) hottest / total), retries, cluster.leaderElections(),
                cluster.isrShrinks(), coordinator.rounds(), coordinator.partitionsMoved(),
                round2(pausedMicros / 1e6), round2(maxPauseMicros / 1000.0), lagSeries);
    }

    private static double ms(LatencyHistogram h, double q) {
        return round2(h.percentileMicros(q) / 1000.0);
    }

    static double round2(double v) {
        return Math.round(v * 100) / 100.0;
    }

    static double round3(double v) {
        return Math.round(v * 1000) / 1000.0;
    }

    static String original(String key) {
        int hash = key.indexOf('#');
        return hash < 0 ? key : key.substring(0, hash);
    }

    static int seqOf(String value) {
        int start = 7; // {"seq":
        int end = value.indexOf(',', start);
        return Integer.parseInt(value, start, end, 10);
    }
}
