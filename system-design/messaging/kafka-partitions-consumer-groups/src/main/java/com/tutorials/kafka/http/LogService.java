package com.tutorials.kafka.http;

import com.tutorials.kafka.broker.Acks;
import com.tutorials.kafka.broker.Cluster;
import com.tutorials.kafka.broker.Errors;
import com.tutorials.kafka.broker.PartitionState;
import com.tutorials.kafka.broker.ProduceResult;
import com.tutorials.kafka.consumer.Assignor;
import com.tutorials.kafka.consumer.GroupCoordinator;
import com.tutorials.kafka.consumer.OffsetStore;
import com.tutorials.kafka.core.Message;
import com.tutorials.kafka.core.Murmur2;
import com.tutorials.kafka.core.TopicPartition;
import com.tutorials.kafka.log.LogConfig;
import com.tutorials.kafka.log.OffsetOutOfRangeException;
import com.tutorials.kafka.log.PartitionLog;
import com.tutorials.kafka.log.Record;
import com.tutorials.kafka.metrics.Metrics;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.TreeMap;
import java.util.function.LongSupplier;

/**
 * The broker cluster behind the HTTP API: topics, produce, fetch and consumer groups, all
 * in one process. Every public method is synchronized on this object, so the HTTP threads
 * see one consistent cluster.
 *
 * <p>Replication is synchronous here: after a produce the followers copy the new records
 * before the call returns, so acks=all is answered at once unless the ISR is too small.
 * Rebalances are synchronous too: when a member joins or leaves, every member rejoins in
 * the same call (two rounds for the cooperative protocol), so the caller sees the final
 * assignment. Consumers that stop polling for the session timeout are removed on the next
 * group request.
 *
 * <p>Clients consume through the server: {@code poll} returns records from the member's
 * partitions and advances its position, {@code commit} stores the positions. A partition
 * that moves to another member restarts from its last committed offset, so anything polled
 * but not committed is delivered again (at least once). The position lives on the server, so
 * when a poll answer gets lost on the way, the next poll goes on behind those records.
 *
 * <p>{@link #maintain} runs retention and compaction; the application calls it once a minute.
 *
 * @author Animesh Kumar Dubey
 */
public final class LogService {

    /** Most partitions over all topics: anybody can create topics, and each one costs memory. */
    static final int MAX_PARTITIONS = 10_000;
    /** Most groups: a group is created by the first join under a new name and stays. */
    static final int MAX_GROUPS = 1_000;

    private final Cluster cluster;
    private final OffsetStore offsets = new OffsetStore();
    private final Map<String, Group> groups = new TreeMap<>();
    private final Map<String, Integer> roundRobin = new HashMap<>();
    private final LongSupplier clock;
    private final Metrics metrics;
    private final long sessionTimeoutMicros;
    private long nextMember;
    private volatile List<Metrics.Sample> lagSamples = List.of();
    private volatile List<Metrics.Sample> groupLagSamples = List.of();
    private volatile List<Metrics.Sample> hwSamples = List.of();
    private volatile List<Metrics.Sample> leoSamples = List.of();
    private volatile List<Metrics.Sample> isrSamples = List.of();
    private volatile List<Metrics.Sample> clusterSamples = List.of();

    private static final class Group {
        final GroupCoordinator coordinator;
        final List<String> topics;
        final Map<String, Map<TopicPartition, Long>> positions = new TreeMap<>();
        long rebalances;

        Group(GroupCoordinator coordinator, List<String> topics) {
            this.coordinator = coordinator;
            this.topics = topics;
        }
    }

    /**
     * @param brokers              brokers in the cluster
     * @param clock                microseconds since some fixed point
     * @param metrics              where to record metrics
     * @param sessionTimeoutMicros consumer session timeout
     */
    public LogService(int brokers, LongSupplier clock, Metrics metrics, long sessionTimeoutMicros) {
        this.cluster = new Cluster(brokers, Cluster.Config.defaults());
        this.clock = clock;
        this.metrics = metrics;
        this.sessionTimeoutMicros = sessionTimeoutMicros;
        registerGauges();
    }

    // ------------------------------------------------------------------ topics

    /**
     * @param name       topic name
     * @param partitions partitions
     * @param rf         replication factor
     * @param minIsr     min.insync.replicas
     * @return the topic
     */
    public synchronized Map<String, Object> createTopic(String name, int partitions, int rf, int minIsr) {
        checkRoomFor(partitions);
        cluster.createTopic(name, partitions, rf, minIsr, LogConfig.defaults());
        return topic(name);
    }

    /**
     * @param name  topic
     * @param total new partition count
     * @return the topic
     */
    public synchronized Map<String, Object> addPartitions(String name, int total) {
        checkRoomFor((long) total - cluster.topic(name).partitions());
        cluster.addPartitions(name, total);
        return topic(name);
    }

    private void checkRoomFor(long more) {
        if (cluster.partitions().size() + more > MAX_PARTITIONS) {
            throw new IllegalStateException("this service holds at most " + MAX_PARTITIONS + " partitions");
        }
    }

    /** @return topic names with their partition counts */
    public synchronized List<Object> topics() {
        List<Object> out = new ArrayList<>();
        for (Cluster.Topic t : cluster.topics()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("name", t.name());
            m.put("partitions", t.partitions());
            m.put("replicationFactor", t.replicationFactor());
            m.put("minInsyncReplicas", t.minIsr());
            out.add(m);
        }
        return out;
    }

    /**
     * @param name topic
     * @return the topic with leader, ISR, high watermark and log end offset per partition
     */
    public synchronized Map<String, Object> topic(String name) {
        Cluster.Topic t = cluster.topic(name);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", t.name());
        m.put("replicationFactor", t.replicationFactor());
        m.put("minInsyncReplicas", t.minIsr());
        List<Object> parts = new ArrayList<>();
        for (int p = 0; p < t.partitions(); p++) {
            PartitionState ps = cluster.state(new TopicPartition(name, p));
            Map<String, Object> pm = new LinkedHashMap<>();
            pm.put("partition", p);
            pm.put("leader", ps.leader());
            pm.put("leaderEpoch", ps.leaderEpoch());
            pm.put("replicas", ps.replicas());
            pm.put("isr", new ArrayList<>(ps.isr()));
            pm.put("highWatermark", ps.highWatermark());
            pm.put("logEndOffset", ps.leader() < 0 ? -1 : cluster.leaderLog(ps.tp()).logEndOffset());
            pm.put("logStartOffset", ps.leader() < 0 ? -1 : cluster.leaderLog(ps.tp()).logStartOffset());
            parts.add(pm);
        }
        m.put("partitions", parts);
        return m;
    }

    // ------------------------------------------------------------------ produce and fetch

    /** One record to produce: {@code partition} is -1 to let the partitioner choose. */
    public record Produce(String key, String value, int partition) {
    }

    /**
     * Produces records. Records with a key go to {@code murmur2(key) % partitions}; records
     * without one are spread round robin.
     *
     * @param topic   topic
     * @param records records, in order
     * @param acks    acks setting
     * @return one result per record, in order
     */
    public synchronized List<Object> produce(String topic, List<Produce> records, Acks acks) {
        long started = System.nanoTime();
        long now = clock.getAsLong();
        int n = cluster.topic(topic).partitions();
        Map<Integer, List<Integer>> byPartition = new TreeMap<>();
        for (int i = 0; i < records.size(); i++) {
            Produce r = records.get(i);
            int p;
            if (r.partition() >= 0) {
                if (r.partition() >= n) {
                    throw new IllegalArgumentException("partition " + r.partition() + " does not exist");
                }
                p = r.partition();
            } else if (r.key() != null) {
                p = Murmur2.partition(r.key(), n);
            } else {
                p = Math.floorMod(roundRobin.merge(topic, 1, Integer::sum), n); // the counter overflows
            }
            byPartition.computeIfAbsent(p, k -> new ArrayList<>()).add(i);
        }
        Object[] results = new Object[records.size()];
        for (Map.Entry<Integer, List<Integer>> e : byPartition.entrySet()) {
            TopicPartition tp = new TopicPartition(topic, e.getKey());
            List<Message> batch = new ArrayList<>();
            for (int i : e.getValue()) {
                batch.add(new Message(records.get(i).key(), records.get(i).value(), now));
            }
            int leader = cluster.leaderOf(tp);
            ProduceResult res = leader < 0 ? ProduceResult.failed(Errors.LEADER_NOT_AVAILABLE)
                    : cluster.produce(leader, tp, batch, acks, -1, -1, now);
            Errors error = res.error();
            if (res.written()) {
                cluster.replicate(tp, now);
                if (acks == Acks.ALL && cluster.commitStatus(tp, res.lastOffset(), res.leaderEpoch())
                        != Cluster.Commit.COMMITTED) {
                    error = Errors.NOT_ENOUGH_REPLICAS_AFTER_APPEND; // written, but not safely
                }
            }
            for (int j = 0; j < e.getValue().size(); j++) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("partition", tp.partition());
                if (res.written()) {
                    m.put("offset", res.baseOffset() + j);
                }
                m.put("error", error.name());
                results[e.getValue().get(j)] = m;
            }
            if (error == Errors.NONE) {
                metrics.counter("kafka_records_produced_total", "records written and acknowledged", "topic", topic,
                        "acks", acks.label()).add(batch.size());
            } else {
                metrics.counter("kafka_produce_errors_total", "records refused or not safely written", "error",
                        error.name()).add(batch.size());
            }
        }
        metrics.histogram("kafka_produce_seconds", "produce call latency by acks", "acks", acks.label())
                .record((System.nanoTime() - started) / 1000);
        return List.of(results);
    }

    /**
     * Reads committed records (up to the high watermark) from a partition.
     *
     * @param topic     topic
     * @param partition partition
     * @param offset    first offset
     * @param max       at most this many
     * @return the records and the high watermark
     */
    public synchronized Map<String, Object> fetch(String topic, int partition, long offset, int max) {
        TopicPartition tp = partitionOf(topic, partition);
        if (cluster.leaderOf(tp) < 0) {
            throw new IllegalStateException(Errors.LEADER_NOT_AVAILABLE.name() + " for " + tp);
        }
        Map<String, Object> m = new LinkedHashMap<>();
        try {
            m.put("records", records(tp, cluster.fetch(tp, offset, max)));
        } catch (OffsetOutOfRangeException e) {
            throw new IllegalArgumentException(Errors.OFFSET_OUT_OF_RANGE.name() + ": log has offsets "
                    + e.logStart() + " to " + e.logEnd());
        }
        m.put("highWatermark", cluster.state(tp).highWatermark());
        return m;
    }

    private TopicPartition partitionOf(String topic, int partition) {
        int n = cluster.topic(topic).partitions();
        if (partition < 0 || partition >= n) {
            throw new NoSuchElementException("no partition " + partition + " in " + topic);
        }
        return new TopicPartition(topic, partition);
    }

    private static List<Object> records(TopicPartition tp, List<Record> rs) {
        List<Object> out = new ArrayList<>();
        for (Record r : rs) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("partition", tp.partition());
            m.put("offset", r.offset());
            m.put("key", r.key());
            m.put("value", r.value());
            out.add(m);
        }
        return out;
    }

    // ------------------------------------------------------------------ brokers

    /**
     * @param broker broker id
     * @return cluster state after the crash
     */
    public synchronized Map<String, Object> crash(int broker) {
        checkBroker(broker);
        cluster.crashBroker(broker, clock.getAsLong());
        return brokers();
    }

    /**
     * @param broker broker id
     * @return cluster state after the restart
     */
    public synchronized Map<String, Object> restart(int broker) {
        checkBroker(broker);
        long now = clock.getAsLong();
        cluster.restartBroker(broker, now);
        for (PartitionState ps : cluster.partitions()) {
            if (ps.leader() >= 0) {
                cluster.replicate(ps.tp(), now);
            }
        }
        return brokers();
    }

    private void checkBroker(int broker) {
        if (!cluster.brokers().contains(broker)) {
            throw new NoSuchElementException("no broker " + broker);
        }
    }

    /** @return brokers and cluster health */
    public synchronized Map<String, Object> brokers() {
        Map<String, Object> m = new LinkedHashMap<>();
        List<Object> bs = new ArrayList<>();
        for (int b : cluster.brokers()) {
            bs.add(Map.of("id", b, "alive", cluster.alive(b)));
        }
        m.put("brokers", bs);
        m.put("underReplicatedPartitions", cluster.underReplicated());
        m.put("offlinePartitions", cluster.offline());
        m.put("leaderElections", cluster.leaderElections());
        return m;
    }

    // ------------------------------------------------------------------ consumer groups

    /**
     * Adds a member to a group (creating the group on first use) and rebalances.
     *
     * @param group    group id
     * @param topics   topics to consume, in any order; a topic named twice counts once (must
     *                 match the group's topics if it exists)
     * @param assignor assignor name, or null for cooperative-sticky
     * @param protocol eager or cooperative, or null for cooperative
     * @return the member id and assignment
     */
    public synchronized Map<String, Object> join(String group, List<String> topics, String assignor, String protocol) {
        long now = clock.getAsLong();
        List<String> ts = topics.stream().distinct().sorted().toList();
        for (String t : ts) {
            cluster.topic(t);
        }
        Group g = groups.get(group);
        if (g == null) {
            if (groups.size() >= MAX_GROUPS) {
                throw new IllegalStateException("this service holds at most " + MAX_GROUPS + " groups");
            }
            GroupCoordinator c = new GroupCoordinator(group,
                    Assignor.named(assignor == null ? "cooperative-sticky" : assignor),
                    GroupCoordinator.Protocol.parse(protocol == null ? "cooperative" : protocol),
                    sessionTimeoutMicros, sessionTimeoutMicros, () -> groupPartitions(ts), offsets);
            g = new Group(c, ts);
            groups.put(group, g);
        } else if (!g.topics.equals(ts)) {
            throw new IllegalArgumentException("group " + group + " consumes " + g.topics);
        }
        expire(g, now);
        String member = "member-" + (++nextMember);
        g.positions.put(member, new HashMap<>());
        rebalance(g, now, g.coordinator.join(member, List.of(), now));
        return member(group, g, member);
    }

    /**
     * @param group  group id
     * @param member member id
     * @return the group after the member left
     */
    public synchronized Map<String, Object> leave(String group, String member) {
        Group g = group(group);
        long now = clock.getAsLong();
        if (!g.coordinator.isMember(member)) {
            throw new NoSuchElementException("no member " + member + " in " + group);
        }
        g.positions.remove(member);
        rebalance(g, now, g.coordinator.leave(member, now));
        return describe(group);
    }

    /**
     * Returns up to {@code max} records from the member's partitions and advances its
     * positions. Counts as a heartbeat.
     *
     * @param group  group id
     * @param member member id
     * @param max    at most this many records
     * @return the records, the generation and the member's assignment
     */
    public synchronized Map<String, Object> poll(String group, String member, int max) {
        Group g = group(group);
        long now = clock.getAsLong();
        expire(g, now);
        requireMember(g, member);
        g.coordinator.heartbeat(member, now);
        Map<TopicPartition, Long> pos = g.positions.computeIfAbsent(member, k -> new HashMap<>());
        List<Object> out = new ArrayList<>();
        for (TopicPartition tp : g.coordinator.assignment(member)) {
            if (out.size() >= max || cluster.leaderOf(tp) < 0) {
                continue;
            }
            long from = pos.computeIfAbsent(tp, k -> startOffset(g, tp));
            List<Record> rs;
            try {
                rs = cluster.fetch(tp, from, max - out.size());
            } catch (OffsetOutOfRangeException e) {
                from = e.logStart(); // auto.offset.reset=earliest
                rs = cluster.fetch(tp, from, max - out.size());
            }
            for (Record r : rs) {
                metrics.histogram("kafka_end_to_end_seconds", "time from produce to first poll").record(
                        Math.max(0, now - r.timestampMicros()));
            }
            out.addAll(records(tp, rs));
            pos.put(tp, rs.isEmpty() ? from : rs.get(rs.size() - 1).offset() + 1);
        }
        metrics.counter("kafka_records_consumed_total", "records returned by poll", "group", group).add(out.size());
        Map<String, Object> m = member(group, g, member);
        m.put("records", out);
        return m;
    }

    private long startOffset(Group g, TopicPartition tp) {
        long committed = g.coordinator.committed(tp);
        return committed >= 0 ? committed : cluster.leaderLog(tp).logStartOffset();
    }

    /**
     * Commits offsets. With no offsets given, commits the member's current positions.
     *
     * @param group   group id
     * @param member  member id
     * @param offsets partition name ({@code topic-p}) to next offset to read, or null
     * @return what was committed
     */
    public synchronized Map<String, Object> commit(String group, String member, Map<String, Long> offsets) {
        Group g = group(group);
        long now = clock.getAsLong();
        expire(g, now);
        Map<TopicPartition, Long> commits = new TreeMap<>();
        if (offsets == null) {
            requireMember(g, member);
            commits.putAll(g.positions.getOrDefault(member, Map.of()));
        } else {
            offsets.forEach((k, v) -> commits.put(TopicPartition.parse(k), v));
        }
        if (!g.coordinator.commit(member, commits, now)) {
            metrics.counter("kafka_commits_refused_total", "commits from a member that does not own the partition")
                    .inc();
            throw new IllegalStateException("commit refused: " + member + " is not a member or does not own every"
                    + " partition in " + commits.keySet() + " (generation " + g.coordinator.generation() + ")");
        }
        g.coordinator.heartbeat(member, now);
        Map<String, Object> m = new LinkedHashMap<>();
        Map<String, Object> done = new TreeMap<>();
        commits.forEach((tp, off) -> done.put(tp.toString(), off));
        m.put("committed", done);
        return m;
    }

    /**
     * @param group group id
     * @return members, assignment, generation and lag per partition
     */
    public synchronized Map<String, Object> describe(String group) {
        Group g = group(group);
        expire(g, clock.getAsLong());
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("group", group);
        m.put("topics", g.topics);
        m.put("assignor", g.coordinator.assignor().name());
        m.put("protocol", g.coordinator.protocol().name().toLowerCase(java.util.Locale.ROOT));
        m.put("generation", g.coordinator.generation());
        m.put("rebalances", g.rebalances);
        Map<String, Object> members = new TreeMap<>();
        for (String id : g.coordinator.members()) {
            List<String> tps = new ArrayList<>();
            for (TopicPartition tp : g.coordinator.assignment(id)) {
                tps.add(tp.toString());
            }
            members.put(id, tps);
        }
        m.put("members", members);
        List<Object> lag = new ArrayList<>();
        long total = 0;
        for (TopicPartition tp : groupPartitions(g.topics)) {
            long hw = cluster.state(tp).highWatermark();
            long committed = g.coordinator.committed(tp);
            long l = Math.max(0, hw - Math.max(0, committed));
            total += l;
            Map<String, Object> pm = new LinkedHashMap<>();
            pm.put("partition", tp.toString());
            pm.put("highWatermark", hw);
            pm.put("committed", committed);
            pm.put("lag", l);
            lag.add(pm);
        }
        m.put("lag", lag);
        m.put("totalLag", total);
        return m;
    }

    private Group group(String group) {
        Group g = groups.get(group);
        if (g == null) {
            throw new NoSuchElementException("no group " + group);
        }
        return g;
    }

    private void requireMember(Group g, String member) {
        if (!g.coordinator.isMember(member)) {
            throw new NoSuchElementException("no member " + member + " (it left or its session expired; join again)");
        }
    }

    private Map<String, Object> member(String group, Group g, String member) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("group", group);
        m.put("memberId", member);
        m.put("generation", g.coordinator.generation());
        List<String> tps = new ArrayList<>();
        for (TopicPartition tp : g.coordinator.assignment(member)) {
            tps.add(tp.toString());
        }
        m.put("assignment", tps);
        return m;
    }

    private List<TopicPartition> groupPartitions(List<String> topics) {
        List<TopicPartition> out = new ArrayList<>();
        for (String t : topics) {
            for (int p = 0; p < cluster.topic(t).partitions(); p++) {
                out.add(new TopicPartition(t, p));
            }
        }
        return out;
    }

    private void expire(Group g, long now) {
        GroupCoordinator.Round r = g.coordinator.expire(now);
        g.positions.keySet().retainAll(g.coordinator.members());
        rebalance(g, now, r);
    }

    /**
     * Finishes a rebalance: while a round is open every member rejoins with what it owns;
     * with the cooperative protocol a round that withheld partitions is followed by a second
     * round that hands them out.
     *
     * @param done a round that already completed, or null
     */
    private void rebalance(Group g, long now, GroupCoordinator.Round done) {
        for (int i = 0; i < 4; i++) {
            if (done != null) {
                g.rebalances++;
                metrics.counter("kafka_group_rebalances_total", "completed rebalance rounds", "group",
                        g.coordinator.group()).inc();
                for (Map.Entry<String, Map<TopicPartition, Long>> e : g.positions.entrySet()) {
                    e.getValue().keySet().retainAll(g.coordinator.assignment(e.getKey()));
                }
                if (g.coordinator.protocol() == GroupCoordinator.Protocol.EAGER || done.moved() == 0) {
                    return;
                }
            } else if (!g.coordinator.rebalancing()) {
                return;
            }
            done = null;
            for (String m : g.coordinator.members()) {
                GroupCoordinator.Round r = g.coordinator.join(m, g.coordinator.assignment(m), now);
                if (r != null) {
                    done = r;
                    break;
                }
            }
            if (done == null) {
                return;
            }
        }
    }

    // ------------------------------------------------------------------ retention

    /**
     * Deletes what retention allows from every topic and compacts the log of committed offsets.
     *
     * @return records removed, counting each replica
     */
    public synchronized long maintain() {
        long now = clock.getAsLong();
        PartitionLog.CompactionResult c = offsets.compact(now);
        return cluster.maintain(now) + c.recordsBefore() - c.recordsAfter();
    }

    /** @return records in the log of committed offsets */
    public synchronized long offsetRecords() {
        return offsets.log().recordCount();
    }

    // ------------------------------------------------------------------ metrics

    /** Takes a snapshot for the gauges; call before scraping. */
    public synchronized void refreshGauges() {
        List<Metrics.Sample> lag = new ArrayList<>();
        List<Metrics.Sample> groupLag = new ArrayList<>();
        for (Map.Entry<String, Group> e : groups.entrySet()) {
            long total = 0;
            for (TopicPartition tp : groupPartitions(e.getValue().topics)) {
                long committed = Math.max(0, e.getValue().coordinator.committed(tp));
                long l = Math.max(0, cluster.state(tp).highWatermark() - committed);
                total += l;
                lag.add(new Metrics.Sample(Map.of("group", e.getKey(), "topic", tp.topic(), "partition",
                        Integer.toString(tp.partition())), l));
            }
            groupLag.add(new Metrics.Sample(Map.of("group", e.getKey()), total));
        }
        List<Metrics.Sample> hw = new ArrayList<>();
        List<Metrics.Sample> leo = new ArrayList<>();
        List<Metrics.Sample> isr = new ArrayList<>();
        for (PartitionState ps : cluster.partitions()) {
            Map<String, String> l = Map.of("topic", ps.tp().topic(), "partition", Integer.toString(ps.tp().partition()));
            hw.add(new Metrics.Sample(l, ps.highWatermark()));
            PartitionLog log = ps.leader() < 0 ? null : cluster.leaderLog(ps.tp());
            leo.add(new Metrics.Sample(l, log == null ? -1 : log.logEndOffset()));
            isr.add(new Metrics.Sample(l, ps.isr().size()));
        }
        long alive = cluster.brokers().stream().filter(cluster::alive).count();
        lagSamples = lag;
        groupLagSamples = groupLag;
        hwSamples = hw;
        leoSamples = leo;
        isrSamples = isr;
        clusterSamples = List.of(
                new Metrics.Sample(Map.of("stat", "brokers_alive"), alive),
                new Metrics.Sample(Map.of("stat", "under_replicated_partitions"), cluster.underReplicated()),
                new Metrics.Sample(Map.of("stat", "offline_partitions"), cluster.offline()),
                new Metrics.Sample(Map.of("stat", "leader_elections"), cluster.leaderElections()),
                new Metrics.Sample(Map.of("stat", "unclean_leader_elections"), cluster.uncleanElections()));
    }

    private void registerGauges() {
        metrics.gauge("kafka_consumer_lag", "high watermark minus committed offset", () -> lagSamples);
        metrics.gauge("kafka_consumer_group_lag", "total lag of a group", () -> groupLagSamples);
        metrics.gauge("kafka_partition_high_watermark", "last committed offset plus one", () -> hwSamples);
        metrics.gauge("kafka_partition_log_end_offset", "leader log end offset", () -> leoSamples);
        metrics.gauge("kafka_partition_isr_size", "in-sync replicas", () -> isrSamples);
        metrics.gauge("kafka_cluster", "cluster health", () -> clusterSamples);
    }

    /** @return the cluster (tests only: callers must synchronize on this service) */
    public Cluster cluster() {
        return cluster;
    }
}
