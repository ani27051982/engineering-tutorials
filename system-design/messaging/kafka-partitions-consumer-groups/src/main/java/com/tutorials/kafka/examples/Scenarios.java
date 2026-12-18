package com.tutorials.kafka.examples;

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
import com.tutorials.kafka.http.Json;
import com.tutorials.kafka.log.LogConfig;
import com.tutorials.kafka.log.OffsetOutOfRangeException;
import com.tutorials.kafka.log.PartitionLog;
import com.tutorials.kafka.log.Record;
import com.tutorials.kafka.log.Segment;
import com.tutorials.kafka.producer.Batch;
import com.tutorials.kafka.producer.Partitioner;
import com.tutorials.kafka.producer.ProduceRequest;
import com.tutorials.kafka.producer.Producer;
import com.tutorials.kafka.producer.ProducerConfig;
import com.tutorials.kafka.sim.Fault;
import com.tutorials.kafka.sim.LoadSimulation;
import com.tutorials.kafka.sim.Result;
import com.tutorials.kafka.sim.Settings;
import com.tutorials.kafka.sim.World;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.SplittableRandom;
import java.util.TreeMap;
import java.util.function.Supplier;

/**
 * The worked examples of the README. Each one is deterministic, runs in well under a
 * second (except the load test) and is checked against {@code tests/regression/golden/}.
 *
 * <ol>
 *   <li>{@code log_segments_retention_compaction}: segments, time and size retention, a
 *       consumer that falls off the end of the log, compaction and tombstones.</li>
 *   <li>{@code replication_acks_and_elections}: acks=0/1/all through a leader crash, the
 *       high watermark, min.insync.replicas and unclean leader election.</li>
 *   <li>{@code producer_batching_and_ordering}: the partitioner, batching and linger,
 *       compression, and the retry reordering and duplicate bugs with their fix.</li>
 *   <li>{@code consumer_groups_and_rebalancing}: the three assignors, eager versus
 *       cooperative rebalancing with the pause measured, session timeout, commit before
 *       versus after processing, lag per partition.</li>
 *   <li>{@code hot_partitions_and_repartitioning}: a skewed key, key salting with a merge
 *       step, and what adding partitions does to key placement.</li>
 *   <li>{@code load_test}: the deterministic load test table.</li>
 * </ol>
 *
 * @author Animesh Kumar Dubey
 */
public final class Scenarios {

    private static final long MS = 1_000;
    private static final long SEC = 1_000_000;

    private Scenarios() {
    }

    /** @return scenario name to a function that runs it */
    public static Map<String, Supplier<Object>> all() {
        Map<String, Supplier<Object>> s = new LinkedHashMap<>();
        s.put("log_segments_retention_compaction", Scenarios::logSegmentsRetentionCompaction);
        s.put("replication_acks_and_elections", Scenarios::replicationAcksAndElections);
        s.put("producer_batching_and_ordering", Scenarios::producerBatchingAndOrdering);
        s.put("consumer_groups_and_rebalancing", Scenarios::consumerGroupsAndRebalancing);
        s.put("hot_partitions_and_repartitioning", Scenarios::hotPartitionsAndRepartitioning);
        s.put("load_test", Scenarios::loadTest);
        return s;
    }

    /**
     * Prints every scenario (or the ones named) as indented JSON.
     *
     * @param args optional scenario names
     */
    public static void main(String[] args) {
        for (Map.Entry<String, Supplier<Object>> e : all().entrySet()) {
            if (args.length > 0 && !List.of(args).contains(e.getKey())) {
                continue;
            }
            System.out.println("=== " + e.getKey() + " ===");
            System.out.println(Json.pretty(e.getValue().get()));
            System.out.println();
        }
    }

    // ================================================================== 1. the log

    static Object logSegmentsRetentionCompaction() {
        Map<String, Object> out = new LinkedHashMap<>();

        // 1a. Segments roll at 512 bytes. One record a second for 60 seconds.
        LogConfig cfg = LogConfig.defaults().withSegmentBytes(512).withRetention(30 * SEC, -1);
        PartitionLog log = new PartitionLog(cfg);
        for (int i = 0; i < 60; i++) {
            log.append("user-" + (i % 6), "{\"n\":" + i + "}", i * SEC, -1, -1, 0, i * SEC);
        }
        Map<String, Object> seg = new LinkedHashMap<>();
        seg.put("config", "segment.bytes=512, retention.ms=30000, one 40 to 41 byte record per second for 60 s");
        seg.put("segments", segments(log));
        seg.put("logEndOffset", log.logEndOffset());
        out.put("segments", seg);

        // 1b. Time retention at t=60 s: whole sealed segments older than 30 s go.
        PartitionLog.RetentionResult rr = log.enforceRetention(60 * SEC);
        Map<String, Object> ret = new LinkedHashMap<>();
        ret.put("at", "t=60 s");
        ret.put("segmentsDeleted", rr.segments());
        ret.put("recordsDeleted", rr.records());
        ret.put("logStartOffset", rr.logStartOffset());
        ret.put("oldestRecordKeptAgeSec", (60 * SEC - log.recordAt(rr.logStartOffset()).timestampMicros()) / SEC);
        ret.put("note", "retention deletes whole segments, so some records older than 30 s survive until"
                + " their segment's newest record is old enough");
        out.put("timeRetention", ret);

        // 1c. A consumer whose committed offset was deleted.
        long committed = 5;
        Map<String, Object> oor = new LinkedHashMap<>();
        oor.put("committedOffset", committed);
        try {
            log.read(committed, 10, log.logEndOffset());
            oor.put("error", "none");
        } catch (OffsetOutOfRangeException e) {
            oor.put("error", "OFFSET_OUT_OF_RANGE");
            oor.put("logStartOffset", e.logStart());
            oor.put("autoOffsetResetEarliest", "resume at " + e.logStart() + ", " + (e.logStart() - committed)
                    + " records were never processed");
            oor.put("autoOffsetResetLatest", "resume at " + log.logEndOffset() + ", "
                    + (log.logEndOffset() - committed) + " records were never processed");
        }
        out.put("consumerFellOffTheLog", oor);

        // 1d. Size retention: keep at most 1,000 bytes.
        PartitionLog sized = new PartitionLog(LogConfig.defaults().withSegmentBytes(512).withRetention(-1, 1000));
        for (int i = 0; i < 60; i++) {
            sized.append("user-" + (i % 6), "{\"n\":" + i + "}", i * SEC, -1, -1, 0, i * SEC);
        }
        long before = sized.sizeBytes();
        PartitionLog.RetentionResult sr = sized.enforceRetention(60 * SEC);
        Map<String, Object> size = new LinkedHashMap<>();
        size.put("config", "retention.bytes=1000");
        size.put("bytesBefore", before);
        size.put("bytesAfter", sized.sizeBytes());
        size.put("segmentsDeleted", sr.segments());
        size.put("logStartOffset", sr.logStartOffset());
        out.put("sizeRetention", size);

        // 1e. Compaction: 5 keys, 8 updates each, then a tombstone for user-3.
        PartitionLog c = new PartitionLog(LogConfig.defaults().withSegmentBytes(256).compacted(10 * SEC));
        long t = 0;
        for (int round = 1; round <= 8; round++) {
            for (int k = 1; k <= 5; k++) {
                c.append("user-" + k, "{\"plan\":\"v" + round + "\"}", t, -1, -1, 0, t);
                t += SEC;
            }
        }
        c.append("user-3", null, t, -1, -1, 0, t); // tombstone at t=40 s
        t += SEC;
        for (int i = 0; i < 6; i++) { // more writes so the tombstone's segment is sealed
            c.append("user-" + (1 + i % 2), "{\"plan\":\"v9\"}", t, -1, -1, 0, t);
            t += SEC;
        }
        Map<String, Object> comp = new LinkedHashMap<>();
        comp.put("config", "cleanup.policy=compact, segment.bytes=256, delete.retention.ms=10000");
        comp.put("written", c.recordCount());
        PartitionLog.CompactionResult first = c.compact(45 * SEC);
        comp.put("firstPass", compaction(first, "t=45 s, tombstone is 5 s old so it is kept"));
        comp.put("afterFirstPass", records(c));
        PartitionLog.CompactionResult second = c.compact(60 * SEC);
        comp.put("secondPass", compaction(second, "t=60 s, tombstone is 20 s old so it is removed"));
        comp.put("afterSecondPass", records(c));
        comp.put("note", "offsets never change: compaction leaves gaps, and the active segment is never cleaned");
        out.put("compaction", comp);

        // 1f. Committed offsets live in a compacted log too.
        OffsetStore offsets = new OffsetStore();
        for (int i = 1; i <= 500; i++) { // a commit every 100 ms for 6 partitions
            for (int p = 0; p < 6; p++) {
                offsets.commit("analytics", new TopicPartition("events", p), i * 10L, i * 100 * MS);
            }
        }
        PartitionLog.CompactionResult oc = offsets.compact(60 * SEC);
        Map<String, Object> os = new LinkedHashMap<>();
        os.put("commits", offsets.commits());
        os.put("recordsBefore", oc.recordsBefore());
        os.put("recordsAfter", oc.recordsAfter());
        os.put("segments", segments(offsets.log()));
        os.put("replayedOffsets", new TreeMap<>(offsets.replay()));
        os.put("note", "a restarted coordinator replays this log; compaction drops every commit a later commit"
                + " replaced, so only the active segment's recent commits are left to replay");
        out.put("offsetsTopic", os);
        return out;
    }

    private static List<Object> segments(PartitionLog log) {
        List<Object> out = new ArrayList<>();
        for (Segment s : log.segments()) {
            out.add(String.format(Locale.ROOT, "base %d, last %d, %d records, %d bytes%s", s.baseOffset(),
                    s.lastOffset(), s.size(), s.bytes(), s.sealed() ? ", sealed" : ", active"));
        }
        return out;
    }

    private static Map<String, Object> compaction(PartitionLog.CompactionResult r, String note) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("at", note);
        m.put("recordsBefore", r.recordsBefore());
        m.put("recordsAfter", r.recordsAfter());
        m.put("tombstonesRemoved", r.tombstonesRemoved());
        m.put("bytesBefore", r.bytesBefore());
        m.put("bytesAfter", r.bytesAfter());
        return m;
    }

    private static List<Object> records(PartitionLog log) {
        List<Object> out = new ArrayList<>();
        for (Record r : log.read(log.logStartOffset(), 1000, log.logEndOffset())) {
            out.add(r.offset() + " " + r.key() + " = " + (r.value() == null ? "(tombstone)" : r.value()));
        }
        return out;
    }

    // ================================================================== 2. replication

    static Object replicationAcksAndElections() {
        Map<String, Object> out = new LinkedHashMap<>();
        TopicPartition tp = new TopicPartition("orders", 0);

        // 2a. acks=0, 1, all through a leader crash while the followers are behind.
        List<Object> rows = new ArrayList<>();
        Map<String, Object> snapshot = null;
        for (Acks acks : List.of(Acks.ZERO, Acks.ONE, Acks.ALL)) {
            Cluster cl = new Cluster(3, Cluster.Config.defaults());
            cl.createTopic("orders", 1, 3, 2, LogConfig.defaults());
            long pid = cl.initProducerId();
            long now = 0;
            int acked = 0;
            int seq = 0;
            List<int[]> waiting = new ArrayList<>(); // {firstSeq, count, lastOffset, epoch}
            for (int b = 0; b < 10; b++) {
                List<Message> batch = messages("order", b * 10, 10, now);
                ProduceResult r = cl.produce(cl.leaderOf(tp), tp, batch, acks, pid, seq, now);
                if (b < 6) {
                    cl.replicate(tp, now); // followers keep up for the first 60 records
                }
                if (acks != Acks.ALL) {
                    acked += r.written() ? 10 : 0;
                } else if (cl.commitStatus(tp, r.lastOffset(), r.leaderEpoch()) == Cluster.Commit.COMMITTED) {
                    acked += 10;
                } else {
                    waiting.add(new int[] {seq, 10});
                }
                seq += 10;
                now += 10 * MS;
            }
            if (acks == Acks.ALL) {
                snapshot = hwSnapshot(cl, tp);
            }
            cl.crashBroker(1, now);
            long newLeaderEnd = cl.leaderLog(tp).logEndOffset();
            int retried = 0;
            if (acks == Acks.ALL) {
                // The producer never got an answer for these: it times out and retries them on the
                // new leader. The idempotent producer keeps its sequence numbers.
                for (int[] w : waiting) {
                    List<Message> again = messages("order", w[0], w[1], now);
                    ProduceResult r = cl.produce(cl.leaderOf(tp), tp, again, acks, pid, w[0], now);
                    cl.replicate(tp, now);
                    if (r.written()) {
                        acked += w[1];
                        retried += w[1];
                    }
                }
            }
            cl.restartBroker(1, now + SEC);
            cl.replicate(tp, now + SEC);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("acks", acks.label());
            row.put("sent", 100);
            row.put("acknowledged", acked);
            row.put("newLeader", cl.leaderOf(tp));
            row.put("newLeaderLogEndAtElection", newLeaderEnd);
            row.put("retriedAfterTimeout", retried);
            row.put("inLogAtEnd", cl.leaderLog(tp).logEndOffset());
            row.put("acknowledgedButLost", Math.max(0, acked - cl.leaderLog(tp).logEndOffset()));
            row.put("truncatedOnOldLeader", cl.truncatedRecords());
            rows.add(row);
        }
        Map<String, Object> a = new LinkedHashMap<>();
        a.put("setup", "3 brokers, replication factor 3, min.insync.replicas 2; 100 records in batches of 10;"
                + " followers copy the first 60, then stop; leader (broker 1) crashes; broker 2 takes over");
        a.put("beforeCrash", snapshot);
        a.put("results", rows);
        out.put("acksThroughFailover", a);

        // 2b. min.insync.replicas: both followers stall for longer than replica.lag.time.max.ms.
        Cluster cl = new Cluster(3, Cluster.Config.defaults().withLagMax(2 * SEC));
        cl.createTopic("orders", 1, 3, 2, LogConfig.defaults());
        cl.produce(1, tp, messages("order", 0, 10, 0), Acks.ALL, -1, -1, 0);
        cl.replicate(tp, 0);
        cl.pauseReplication(2, true);
        cl.pauseReplication(3, true);
        cl.produce(1, tp, messages("order", 10, 10, MS), Acks.ONE, -1, -1, MS);
        int shrunk = cl.checkIsr(3 * SEC);
        Map<String, Object> min = new LinkedHashMap<>();
        min.put("isrAfterStall", cl.state(tp).isr().toString());
        min.put("isrShrinks", shrunk);
        min.put("produceAcksAll", cl.produce(1, tp, messages("order", 20, 1, 3 * SEC), Acks.ALL, -1, -1,
                3 * SEC).error().name());
        min.put("produceAcksOne", cl.produce(1, tp, messages("order", 21, 1, 3 * SEC), Acks.ONE, -1, -1,
                3 * SEC).error().name());
        min.put("note", "acks=all with min.insync.replicas=2 refuses writes that only one copy would hold;"
                + " acks=1 keeps accepting them and they are lost if broker 1 dies now");
        out.put("minInsyncReplicas", min);

        // 2c. Unclean leader election with min.insync.replicas=1.
        List<Object> unclean = new ArrayList<>();
        for (boolean allow : List.of(false, true)) {
            Cluster u = new Cluster(3, Cluster.Config.defaults().withLagMax(2 * SEC).withUnclean(allow));
            u.createTopic("orders", 1, 3, 1, LogConfig.defaults());
            u.produce(1, tp, messages("order", 0, 50, 0), Acks.ALL, -1, -1, 0);
            u.replicate(tp, 0);
            u.pauseReplication(2, true);
            u.pauseReplication(3, true);
            u.produce(1, tp, messages("order", 50, 50, MS), Acks.ALL, -1, -1, MS);
            u.checkIsr(3 * SEC);
            long committedBefore = u.state(tp).highWatermark();
            u.pauseReplication(2, false);
            u.pauseReplication(3, false);
            u.crashBroker(1, 3 * SEC);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("uncleanLeaderElectionEnable", allow);
            row.put("isrBeforeCrash", "[1]");
            row.put("committedBeforeCrash", committedBefore);
            row.put("leaderAfterCrash", u.leaderOf(tp) < 0 ? "none (partition offline)" : "broker " + u.leaderOf(tp));
            row.put("offlinePartitions", u.offline());
            u.restartBroker(1, 60 * SEC);
            u.replicate(tp, 60 * SEC);
            row.put("leaderAfterBroker1Returns", "broker " + u.leaderOf(tp));
            row.put("recordsAtEnd", u.leaderLog(tp).logEndOffset());
            row.put("committedRecordsLost", committedBefore - u.leaderLog(tp).logEndOffset());
            unclean.add(row);
        }
        Map<String, Object> uc = new LinkedHashMap<>();
        uc.put("setup", "min.insync.replicas 1, followers stalled, 100 records committed by broker 1 alone"
                + " (followers hold 50), then broker 1 crashes for 57 s");
        uc.put("results", unclean);
        out.put("uncleanLeaderElection", uc);
        return out;
    }

    private static Map<String, Object> hwSnapshot(Cluster cl, TopicPartition tp) {
        PartitionState ps = cl.state(tp);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("leaderLogEnd", cl.log(1, tp).logEndOffset());
        m.put("follower2LogEnd", cl.log(2, tp).logEndOffset());
        m.put("follower3LogEnd", cl.log(3, tp).logEndOffset());
        m.put("highWatermark", ps.highWatermark());
        m.put("isr", ps.isr().toString());
        m.put("consumerCanRead", cl.fetch(tp, 0, 1000).size());
        return m;
    }

    private static List<Message> messages(String prefix, int from, int count, long now) {
        List<Message> out = new ArrayList<>();
        for (int i = from; i < from + count; i++) {
            out.add(new Message(prefix + "-" + i, "{\"" + prefix + "\":" + i + "}", now));
        }
        return out;
    }

    // ================================================================== 3. producer

    static Object producerBatchingAndOrdering() {
        Map<String, Object> out = new LinkedHashMap<>();

        Map<String, Object> keys = new LinkedHashMap<>();
        for (String k : List.of("user-1", "user-2", "order-42", "order-43", "user-0")) {
            keys.put(k, "murmur2 " + Integer.toHexString(Murmur2.hash(k.getBytes(java.nio.charset.StandardCharsets.UTF_8)))
                    + ", partition " + Murmur2.partition(k, 12) + " of 12");
        }
        out.put("keyToPartition", keys);

        ProducerConfig base = ProducerConfig.defaults();
        List<Object> rows = new ArrayList<>();
        rows.add(batching("keyed, linger 0 ms", base.withLinger(0), true));
        rows.add(batching("keyed, linger 5 ms", base, true));
        rows.add(batching("keyed, linger 20 ms", base.withLinger(20 * MS), true));
        rows.add(batching("keyed, linger 5 ms, no compression", base.withCompression(false), true));
        rows.add(batching("no key, round robin, linger 0 ms",
                base.withLinger(0).withNullKeys(Partitioner.NullKeys.ROUND_ROBIN), false));
        rows.add(batching("no key, sticky, linger 0 ms", base.withLinger(0), false));
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("workload", "20,000 records/s for 2 s, about 110 bytes each, 12 partitions on 3 brokers,"
                + " 2 ms round trip, at most 5 requests in flight per broker");
        b.put("brokerCost", "150 us per request plus 20 us per KB on the wire");
        b.put("results", rows);
        out.put("batching", b);

        out.put("retriesReorderKey", List.of(reorder(false), reorder(true)));
        out.put("lostResponseRetry", List.of(lostResponse(false), lostResponse(true)));

        // The same bugs at scale, through a broker crash.
        List<Object> scale = new ArrayList<>();
        for (boolean idem : List.of(false, true)) {
            Settings s = LoadSimulation.standard();
            s.name = idem ? "idempotent" : "not idempotent";
            s.durationMicros = 8 * SEC;
            s.drainMicros = 3 * SEC;
            s.ratePerSec = 10_000;
            s.faults.clear();
            s.faults.add(Fault.at(3_000, Fault.Kind.CRASH_BROKER, 2));
            s.faults.add(Fault.at(6_000, Fault.Kind.RESTART_BROKER, 2));
            s.producer = s.producer.withIdempotence(idem);
            Result r = new World(s).run();
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("producer", s.name);
            row.put("produced", r.produced());
            row.put("acked", r.acked());
            row.put("failed", r.failed());
            row.put("retries", r.retries());
            row.put("writtenTwice", r.logDuplicates());
            row.put("processedOutOfKeyOrder", r.outOfOrder());
            row.put("lost", r.lost());
            row.put("produceP99Ms", r.produceP99());
            scale.add(row);
        }
        Map<String, Object> sc = new LinkedHashMap<>();
        sc.put("setup", "10,000 records/s for 8 s, acks=all, max.in.flight 5, broker 2 crashes at 3 s and returns"
                + " at 6 s");
        sc.put("results", scale);
        out.put("atScale", sc);
        return out;
    }

    private static Map<String, Object> batching(String label, ProducerConfig cfg, boolean keyed) {
        int partitions = 12;
        long rtt = 2 * MS;
        long duration = 2 * SEC;
        long gap = 50; // 20,000 records/s
        Producer.Metadata md = new Producer.Metadata() {
            @Override
            public int partitions(String topic) {
                return partitions;
            }

            @Override
            public int leader(TopicPartition tp) {
                return tp.partition() % 3 + 1;
            }
        };
        List<Long> latencies = new ArrayList<>();
        Producer p = new Producer(cfg, md, 1, 7, (batch, res, now) -> {
            for (Message m : batch.messages()) {
                latencies.add(now - m.timestampMicros());
            }
        });
        SplittableRandom rnd = new SplittableRandom(42);
        String[] actions = {"view", "click", "scroll", "purchase"};
        PriorityQueue<long[]> answers = new PriorityQueue<>((x, y) -> Long.compare(x[0], y[0]));
        Map<Long, ProduceRequest> sent = new HashMap<>();
        long now = 0;
        long nextArrival = 0;
        int n = 0;
        boolean blocked = false;
        while (true) {
            long nextAnswer = answers.isEmpty() ? Long.MAX_VALUE : answers.peek()[0];
            // A batch that is ready but held back by max.in.flight waits for the next answer.
            long ready = blocked ? Long.MAX_VALUE : p.nextReadyMicros(now);
            long next = Math.min(Math.min(nextArrival < duration ? nextArrival : Long.MAX_VALUE, nextAnswer),
                    Math.max(ready, now));
            if (next == Long.MAX_VALUE) {
                break;
            }
            now = next;
            while (!answers.isEmpty() && answers.peek()[0] <= now) {
                ProduceRequest r = sent.remove(answers.poll()[1]);
                Map<Long, ProduceResult> ok = new HashMap<>();
                for (Batch b : r.batches()) {
                    ok.put(b.id(), new ProduceResult(Errors.NONE, 0, b.size() - 1, 0));
                }
                p.onResponse(r.id(), ok, now);
            }
            if (nextArrival <= now && nextArrival < duration) {
                int user = rnd.nextInt(5_000);
                String value = String.format(Locale.ROOT,
                        "{\"user\":\"user-%d\",\"action\":\"%s\",\"page\":\"/products/%d\",\"seq\":%d}", user,
                        actions[rnd.nextInt(actions.length)], rnd.nextInt(200), n++);
                p.send("events", keyed ? "user-" + user : null, value, null, now);
                nextArrival += gap;
            }
            for (ProduceRequest r : p.drain(now)) {
                answers.add(new long[] {now + rtt, r.id()});
                sent.put(r.id(), r);
            }
            blocked = p.nextReadyMicros(now) <= now;
            if (p.queuedRecords() == 0 && answers.isEmpty() && nextArrival >= duration) {
                break;
            }
        }
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("config", label);
        row.put("requests", p.requestsSent());
        row.put("batches", p.batchesSent());
        row.put("recordsPerBatch", round2((double) p.recordsSent() / p.batchesSent()));
        row.put("wireBytesPerRecord", round2((double) p.bytesSent() / p.recordsSent()));
        row.put("compressionRatio", round3((double) p.bytesSent() / p.uncompressedBytes()));
        double brokerMsPerSec = (p.requestsSent() * 150.0 + p.bytesSent() / 1024.0 * 20) / 1000.0
                / (duration / (double) SEC);
        row.put("brokerBusyMsPerSec", round2(brokerMsPerSec));
        latencies.sort(Long::compare);
        row.put("sendToAckP50Ms", round2(latencies.get(latencies.size() / 2) / 1000.0));
        row.put("sendToAckP99Ms", round2(latencies.get((int) (latencies.size() * 0.99)) / 1000.0));
        return row;
    }

    /** A producer wired straight to a cluster, where the example decides what the network does. */
    private static final class Wire {
        final Cluster cluster = new Cluster(3, Cluster.Config.defaults());
        final Producer producer;
        final List<String> problems = new ArrayList<>();
        long now;

        Wire(boolean idempotent) {
            cluster.createTopic("orders", 6, 3, 2, LogConfig.defaults());
            ProducerConfig cfg = ProducerConfig.defaults().withLinger(0).withIdempotence(idempotent)
                    .withRetries(Integer.MAX_VALUE, 100 * MS);
            producer = new Producer(cfg, new Producer.Metadata() {
                @Override
                public int partitions(String topic) {
                    return cluster.topic(topic).partitions();
                }

                @Override
                public int leader(TopicPartition tp) {
                    return cluster.leaderOf(tp);
                }
            }, cluster.initProducerId(), 1, (batch, res, at) -> {
                if (!res.written()) {
                    problems.add(batch.messages().get(0).value() + ": " + res.error().name());
                }
            });
        }

        ProduceRequest send(String key, String value) {
            producer.send("orders", key, value, null, now);
            List<ProduceRequest> rs = producer.drain(now);
            return rs.isEmpty() ? null : rs.get(0);
        }

        /** The broker gets the request; {@code answer} says whether its reply reaches the producer. */
        void deliver(ProduceRequest r, boolean answer) {
            Map<Long, ProduceResult> results = new HashMap<>();
            for (Batch b : r.batches()) {
                ProduceResult res = cluster.produce(r.broker(), b.tp(), b.messages(), Acks.ALL,
                        producer.producerId(), b.firstSeq(), now);
                cluster.replicate(b.tp(), now);
                if (res.error() == Errors.OUT_OF_ORDER_SEQUENCE || res.error() == Errors.DUPLICATE_SEQUENCE) {
                    problems.add(b.messages().get(0).value() + ": broker answered " + res.error().name());
                }
                results.put(b.id(), res);
            }
            if (answer) {
                producer.onResponse(r.id(), results, now);
            }
        }

        /** Lets time pass and delivers everything the producer sends, until it is idle. */
        void settle() {
            for (int i = 0; i < 100 && (producer.queuedRecords() > 0 || !producer.outstanding().isEmpty()); i++) {
                now += 1_100 * MS; // past the request timeout and the retry backoff
                for (ProduceRequest r : producer.outstanding()) {
                    producer.onTimeout(r.id(), now);
                }
                for (int j = 0; j < 10; j++) {
                    for (ProduceRequest r : producer.drain(now)) {
                        deliver(r, true);
                    }
                }
            }
        }

        List<String> log(String key) {
            TopicPartition tp = new TopicPartition("orders", Murmur2.partition(key, 6));
            List<String> out = new ArrayList<>();
            for (Record r : cluster.fetch(tp, 0, 1000)) {
                out.add(r.offset() + " " + r.value());
            }
            return out;
        }
    }

    /**
     * @param idempotent use the idempotent producer
     * @return the scripted reordering example
     */
    public static Map<String, Object> reorder(boolean idempotent) {
        Wire w = new Wire(idempotent);
        ProduceRequest created = w.send("order-42", "created");
        w.now += MS;
        ProduceRequest paid = w.send("order-42", "paid");
        // The network drops the first request; the second gets through.
        w.deliver(paid, true);
        w.settle(); // the first request times out and is retried
        w.send("order-42", "shipped");
        w.settle();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("producer", idempotent ? "idempotent (enable.idempotence=true)" : "retries without idempotence");
        m.put("script", "send created (request " + created.id() + ", lost in the network), send paid (request "
                + paid.id() + ", delivered), created times out and is retried, send shipped");
        m.put("partitionLog", w.log("order-42"));
        m.put("brokerAnswers", w.problems);
        m.put("orderKept", w.log("order-42").equals(List.of("0 created", "1 paid", "2 shipped")));
        return m;
    }

    /**
     * @param idempotent use the idempotent producer
     * @return the scripted lost-response example
     */
    public static Map<String, Object> lostResponse(boolean idempotent) {
        Wire w = new Wire(idempotent);
        ProduceRequest r = w.send("order-7", "refund 30.00");
        w.deliver(r, false); // written, but the answer is lost
        w.settle();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("producer", idempotent ? "idempotent (enable.idempotence=true)" : "retries without idempotence");
        m.put("script", "send refund, the broker writes it, the reply is lost, the producer times out and retries");
        m.put("partitionLog", w.log("order-7"));
        m.put("brokerAnswers", w.problems);
        m.put("writtenOnce", w.log("order-7").size() == 1);
        return m;
    }

    // ================================================================== 4. consumer groups

    static Object consumerGroupsAndRebalancing() {
        Map<String, Object> out = new LinkedHashMap<>();

        // 4a. Assignors.
        List<TopicPartition> twoTopics = new ArrayList<>();
        for (String t : List.of("orders", "payments")) {
            for (int p = 0; p < 3; p++) {
                twoTopics.add(new TopicPartition(t, p));
            }
        }
        List<TopicPartition> twelve = new ArrayList<>();
        for (int p = 0; p < 12; p++) {
            twelve.add(new TopicPartition("events", p));
        }
        Map<String, Object> asg = new LinkedHashMap<>();
        for (String name : List.of("range", "roundrobin", "cooperative-sticky")) {
            Assignor a = Assignor.named(name);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("twoTopicsThreePartitionsTwoMembers", describe(a.assign(List.of("c0", "c1"), twoTopics, Map.of())));
            Map<String, List<TopicPartition>> six = a.assign(members(6), twelve, Map.of());
            Map<String, List<TopicPartition>> seven = a.assign(members(7), twelve, six);
            Map<String, List<TopicPartition>> five = a.assign(remove(members(6), "c2"), twelve, without(six, "c2"));
            m.put("twelvePartitionsSixMembers", describe(six));
            m.put("movedWhenC6Joins", moved(six, seven));
            m.put("movedWhenC2Leaves", moved(six, five));
            asg.put(name, m);
        }
        asg.put("note", "moved counts partitions whose owner changed. The least possible is 1 when c6 joins"
                + " (12 partitions over 7 members) and 2 when c2 leaves (its own two)");
        out.put("assignors", asg);

        // 4b. Eager versus cooperative: the pause when a seventh consumer joins.
        List<Object> pause = new ArrayList<>();
        for (String mode : List.of("eager/range", "eager/cooperative-sticky", "cooperative/cooperative-sticky")) {
            Settings s = groupSettings();
            s.protocol = GroupCoordinator.Protocol.parse(mode.split("/")[0]);
            s.assignor = mode.split("/")[1];
            s.faults.add(Fault.at(3_000, Fault.Kind.ADD_CONSUMER, 6));
            World w = new World(s);
            Result r = w.run();
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("protocol", mode);
            row.put("rebalanceRounds", r.rebalanceRounds() - 1);
            row.put("partitionsMoved", r.partitionsMoved());
            row.put("partitionsStopped", w.pauseEpisodes());
            row.put("pausedPartitionSec", r.pausedPartitionSec());
            row.put("longestPauseMs", r.maxPartitionPauseMs());
            row.put("e2eP99Ms", r.e2eP99());
            pause.add(row);
        }
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("setup", "3,000 records/s for 6 s, 12 partitions, 6 consumers at 1.5 ms per record, a 7th joins at"
                + " 3 s; rounds after the first assignment");
        p.put("results", pause);
        out.put("scaleOutPause", p);

        // 4c. Session timeout: how long a crashed consumer's partitions sit idle.
        List<Object> session = new ArrayList<>();
        for (long timeout : List.of(1 * SEC, 3 * SEC, 10 * SEC)) {
            Settings s = groupSettings();
            s.durationMicros = 14 * SEC;
            s.sessionTimeoutMicros = timeout;
            s.faults.add(Fault.at(2_000, Fault.Kind.CRASH_CONSUMER, 1));
            Result r = new World(s).run();
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("sessionTimeoutMs", timeout / MS);
            row.put("longestPauseMs", r.maxPartitionPauseMs());
            row.put("maxPartitionLag", r.maxPartitionLag());
            row.put("e2eP99Ms", r.e2eP99());
            session.add(row);
        }
        Map<String, Object> st = new LinkedHashMap<>();
        st.put("setup", "consumer c1 dies at 2 s without leaving the group; heartbeats every 250 ms");
        st.put("results", session);
        out.put("sessionTimeout", st);

        // 4d. Commit before versus after processing, with a consumer crash mid-batch.
        List<Object> commit = new ArrayList<>();
        for (boolean before : List.of(true, false)) {
            Settings s = groupSettings();
            s.ratePerSec = 3_600;
            s.drainMicros = 4 * SEC;
            s.commitBeforeProcessing = before;
            s.faults.add(Fault.at(2_000, Fault.Kind.CRASH_CONSUMER, 1));
            s.faults.add(Fault.at(2_500, Fault.Kind.RESTART_CONSUMER, 1));
            s.faults.add(Fault.at(4_000, Fault.Kind.CRASH_CONSUMER, 3));
            s.faults.add(Fault.at(4_500, Fault.Kind.RESTART_CONSUMER, 3));
            Result r = new World(s).run();
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("commit", before ? "before processing (at most once)" : "after processing (at least once)");
            row.put("acked", r.acked());
            row.put("processed", r.consumed());
            row.put("neverProcessed", r.backlog());
            row.put("processedTwice", r.duplicatesProcessed());
            commit.add(row);
        }
        Map<String, Object> cm = new LinkedHashMap<>();
        cm.put("setup", "3,600 records/s for 6 s (consumers 90% busy), c1 and c3 crash in the middle of a batch"
                + " at 2 s and 4 s and are replaced 0.5 s later; 4 s to drain");
        cm.put("results", commit);
        out.put("commitTiming", cm);

        // 4e. Lag per partition when the group is too small.
        List<Object> lag = new ArrayList<>();
        for (int consumers : List.of(3, 6)) {
            Settings s = groupSettings();
            s.consumers = consumers;
            s.durationMicros = 4 * SEC;
            s.drainMicros = 0;
            World w = new World(s);
            Result r = w.run();
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("consumers", consumers);
            row.put("capacityRecordsPerSec", (long) (consumers * SEC / s.processingMicros));
            row.put("totalLagAt4s", r.finalLag());
            List<Object> parts = new ArrayList<>();
            for (Map.Entry<Integer, long[]> e : w.lagByPartition().entrySet()) {
                parts.add(String.format(Locale.ROOT, "p%d hw %d committed %d lag %d", e.getKey(), e.getValue()[0],
                        e.getValue()[1], e.getValue()[2]));
            }
            row.put("perPartition", parts);
            lag.add(row);
        }
        Map<String, Object> lg = new LinkedHashMap<>();
        lg.put("setup", "3,000 records/s for 4 s, 1.5 ms per record; lag = high watermark - committed offset");
        lg.put("results", lag);
        out.put("lagPerPartition", lg);
        return out;
    }

    private static Settings groupSettings() {
        Settings s = new Settings();
        s.name = "group";
        s.ratePerSec = 3_000;
        s.durationMicros = 6 * SEC;
        s.drainMicros = 2 * SEC;
        s.processingMicros = 1_500;
        return s;
    }

    private static List<String> members(int n) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            out.add("c" + i);
        }
        return out;
    }

    private static List<String> remove(List<String> list, String who) {
        List<String> out = new ArrayList<>(list);
        out.remove(who);
        return out;
    }

    private static Map<String, List<TopicPartition>> without(Map<String, List<TopicPartition>> m, String who) {
        Map<String, List<TopicPartition>> out = new TreeMap<>(m);
        out.remove(who);
        return out;
    }

    private static Map<String, Object> describe(Map<String, List<TopicPartition>> a) {
        Map<String, Object> out = new TreeMap<>();
        a.forEach((member, tps) -> {
            List<String> names = new ArrayList<>();
            for (TopicPartition tp : tps) {
                names.add(tp.toString());
            }
            out.put(member, String.join(" ", names));
        });
        return out;
    }

    private static int moved(Map<String, List<TopicPartition>> before, Map<String, List<TopicPartition>> after) {
        Map<TopicPartition, String> owner = new HashMap<>();
        before.forEach((m, tps) -> tps.forEach(tp -> owner.put(tp, m)));
        int moved = 0;
        for (Map.Entry<String, List<TopicPartition>> e : after.entrySet()) {
            for (TopicPartition tp : e.getValue()) {
                if (!e.getKey().equals(owner.get(tp))) {
                    moved++;
                }
            }
        }
        return moved;
    }

    // ================================================================== 5. hot partitions

    static Object hotPartitionsAndRepartitioning() {
        Map<String, Object> out = new LinkedHashMap<>();

        List<Object> rows = new ArrayList<>();
        World salted = null;
        for (int variant = 0; variant < 3; variant++) {
            Settings s = groupSettings();
            s.ratePerSec = 6_000;
            s.processingMicros = 600;
            s.durationMicros = 6 * SEC;
            s.drainMicros = 4 * SEC;
            s.name = variant == 0 ? "Zipf 0.6 keys only" : variant == 1 ? "user-0 is 30% of traffic"
                    : "user-0 salted over 8 sub-keys";
            s.hotKeyShare = variant == 0 ? 0 : 0.30;
            s.salt = variant == 2 ? 8 : 1;
            World w = new World(s);
            Result r = w.run();
            if (variant == 2) {
                salted = w;
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("workload", s.name);
            row.put("hottestPartitionShare", r.hottestPartitionShare());
            row.put("maxPartitionLag", r.maxPartitionLag());
            row.put("e2eP50Ms", r.e2eP50());
            row.put("e2eP99Ms", r.e2eP99());
            row.put("backlogAtEnd", r.backlog());
            row.put("outOfOrderPerOriginalKey", r.outOfOrderAcrossSalts());
            rows.add(row);
        }
        Map<String, Object> hot = new LinkedHashMap<>();
        hot.put("setup", "6,000 records/s for 6 s plus 4 s to drain, 12 partitions, 6 consumers at 0.6 ms per record"
                + " (one partition can be drained at about 1,667 records/s)");
        hot.put("results", rows);
        out.put("hotKey", hot);

        // The merge step: per-sub-key counts are summed back into one per original key.
        Map<String, Long> perSubKey = new TreeMap<>();
        Map<String, Integer> partitionOf = new TreeMap<>();
        for (PartitionState ps : salted.cluster().partitions()) {
            PartitionLog log = salted.cluster().leaderLog(ps.tp());
            long from = log.logStartOffset();
            while (from < log.logEndOffset()) {
                List<Record> chunk = log.read(from, 10_000, log.logEndOffset());
                for (Record r : chunk) {
                    if (r.key().startsWith("user-0#")) {
                        perSubKey.merge(r.key(), 1L, Long::sum);
                        partitionOf.put(r.key(), ps.tp().partition());
                    }
                }
                from = chunk.get(chunk.size() - 1).offset() + 1;
            }
        }
        List<Object> subs = new ArrayList<>();
        long total = 0;
        for (Map.Entry<String, Long> e : perSubKey.entrySet()) {
            subs.add(e.getKey() + " on p" + partitionOf.get(e.getKey()) + ": " + e.getValue());
            total += e.getValue();
        }
        Map<String, Object> merge = new LinkedHashMap<>();
        merge.put("subKeys", subs);
        merge.put("mergedCountForUser0", total);
        merge.put("note", "each consumer counts its sub-keys; a second step (or a second topic keyed by the"
                + " original key) adds them up. Order across sub-keys is not kept");
        out.put("saltingMergeStep", merge);

        // Adding partitions changes murmur2(key) % n for most keys.
        Map<String, Object> grow = new LinkedHashMap<>();
        for (int[] change : new int[][] {{6, 8}, {6, 12}, {12, 24}}) {
            int movedKeys = 0;
            for (int i = 0; i < 10_000; i++) {
                String k = "user-" + i;
                if (Murmur2.partition(k, change[0]) != Murmur2.partition(k, change[1])) {
                    movedKeys++;
                }
            }
            grow.put(change[0] + " to " + change[1] + " partitions", String.format(Locale.ROOT,
                    "%d of 10,000 keys move (%.1f%%)", movedKeys, movedKeys / 100.0));
        }
        out.put("keysMovedByAddingPartitions", grow);

        Cluster cl = new Cluster(3, Cluster.Config.defaults());
        cl.createTopic("orders", 6, 3, 2, LogConfig.defaults());
        String key = firstMovingKey(6, 8);
        TopicPartition before = new TopicPartition("orders", Murmur2.partition(key, 6));
        for (int i = 0; i < 200; i++) { // a backlog on the old partition
            cl.produce(cl.leaderOf(before), before, messages("backlog", i, 1, 0), Acks.ONE, -1, -1, 0);
        }
        cl.produce(cl.leaderOf(before), before, List.of(new Message(key, "created", 0)), Acks.ONE, -1, -1, 0);
        cl.addPartitions("orders", 8);
        TopicPartition after = new TopicPartition("orders", Murmur2.partition(key, 8));
        cl.produce(cl.leaderOf(after), after, List.of(new Message(key, "paid", MS)), Acks.ONE, -1, -1, MS);
        for (PartitionState ps : cl.partitions()) {
            cl.replicate(ps.tp(), MS);
        }
        Map<String, Object> ex = new LinkedHashMap<>();
        ex.put("key", key);
        ex.put("createdWrittenTo", before + " offset " + (cl.leaderLog(before).logEndOffset() - 1) + " (behind 200"
                + " other records)");
        ex.put("paidWrittenTo", after + " offset " + (cl.leaderLog(after).logEndOffset() - 1)
                + (after.partition() >= 6 ? " (a new, empty partition)" : " (no backlog in front of it)"));
        ex.put("consequence", "two consumers read the two partitions independently; the one on " + after
                + " sees paid first, so the per-key order the consumer relied on is gone");
        ex.put("safeWays", List.of("create the topic with enough partitions up front",
                "or create a new topic with more partitions, stop producers, drain the old topic, then switch"));
        out.put("addingPartitionsBreaksOrder", ex);
        return out;
    }

    private static String firstMovingKey(int from, int to) {
        for (int i = 42;; i++) {
            String k = "order-" + i;
            if (Murmur2.partition(k, from) != Murmur2.partition(k, to)) {
                return k;
            }
        }
    }

    // ================================================================== 6. load test

    static Object loadTest() {
        Settings w = LoadSimulation.standard();
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, Object> wl = new LinkedHashMap<>();
        wl.put("ratePerSec", (long) w.ratePerSec);
        wl.put("durationMs", w.durationMicros / MS);
        wl.put("drainMs", w.drainMicros / MS);
        wl.put("brokers", w.brokers);
        wl.put("partitions", w.partitions);
        wl.put("replicationFactor", w.replicationFactor);
        wl.put("minInsyncReplicas", w.minIsr);
        wl.put("producers", w.producers);
        wl.put("consumers", w.consumers);
        wl.put("keys", w.keys);
        List<Object> faults = new ArrayList<>();
        for (Fault f : w.faults) {
            faults.add(String.format(Locale.ROOT, "%d ms %s %d", f.atMicros() / MS, f.kind(), f.target()));
        }
        wl.put("faults", faults);
        out.put("workload", wl);
        List<Object> rows = new ArrayList<>();
        for (Result r : cachedResults()) {
            rows.add(row(r));
        }
        out.put("results", rows);
        return out;
    }

    private static List<Result> cache;

    /** @return the load simulation results, computed once per JVM (they take several seconds) */
    public static synchronized List<Result> cachedResults() {
        if (cache == null) {
            cache = LoadSimulation.runAll();
        }
        return cache;
    }

    /**
     * @param r a result
     * @return the result as a golden-file row
     */
    public static Map<String, Object> row(Result r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("config", r.config());
        m.put("produced", r.produced());
        m.put("acked", r.acked());
        m.put("failed", r.failed());
        m.put("lost", r.lost());
        m.put("writtenTwice", r.logDuplicates());
        m.put("processedTwice", r.duplicatesProcessed());
        m.put("outOfOrder", r.outOfOrder());
        m.put("backlogAtEnd", r.backlog());
        m.put("produceP50Ms", r.produceP50());
        m.put("produceP95Ms", r.produceP95());
        m.put("produceP99Ms", r.produceP99());
        m.put("e2eP50Ms", r.e2eP50());
        m.put("e2eP95Ms", r.e2eP95());
        m.put("e2eP99Ms", r.e2eP99());
        m.put("requests", r.requests());
        m.put("recordsPerBatch", r.avgBatchRecords());
        m.put("compressionRatio", r.compressionRatio());
        m.put("wireMBps", r.wireMBps());
        m.put("brokerUtilization", r.brokerUtilization());
        m.put("maxLag", r.maxLag());
        m.put("maxPartitionLag", r.maxPartitionLag());
        m.put("hottestPartitionShare", r.hottestPartitionShare());
        m.put("retries", r.retries());
        m.put("leaderElections", r.leaderElections());
        m.put("isrShrinks", r.isrShrinks());
        m.put("rebalanceRounds", r.rebalanceRounds());
        m.put("partitionsMoved", r.partitionsMoved());
        m.put("pausedPartitionSec", r.pausedPartitionSec());
        m.put("longestPauseMs", r.maxPartitionPauseMs());
        List<Object> series = new ArrayList<>();
        for (long[] p : r.lagSeries()) {
            series.add(Arrays.asList(p[0], p[1], p[2]));
        }
        m.put("lagEverySecond", series);
        return m;
    }

    static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    static double round3(double v) {
        return Math.round(v * 1000.0) / 1000.0;
    }
}
