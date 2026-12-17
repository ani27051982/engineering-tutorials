package regression;

import com.tutorials.messagequeue.loadtest.ReplicationSimulation;
import com.tutorials.messagequeue.log.IndexLookup;
import com.tutorials.messagequeue.log.LogSegment;
import com.tutorials.messagequeue.log.PartitionLog;
import com.tutorials.messagequeue.log.RetentionPolicy;
import com.tutorials.messagequeue.log.TopicPartition;
import com.tutorials.messagequeue.replication.Acks;
import com.tutorials.messagequeue.replication.ProduceResult;
import com.tutorials.messagequeue.replication.ProducerClient;
import com.tutorials.messagequeue.replication.ProducerClient.Batch;
import com.tutorials.messagequeue.replication.ProducerClient.Fault;
import com.tutorials.messagequeue.replication.ReplicatedPartition;
import com.tutorials.messagequeue.replication.ReplicationCluster;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Golden scenarios of the "going deeper" part: replication and failover, the idempotent
 * producer, the segment indexes and the load simulation. Registered in
 * {@link GoldenScenarios#all()}; everything runs on explicit time, nothing is random
 * except the seeded simulation.
 *
 * @author Animesh Kumar Dubey
 */
final class AdvancedGoldenScenarios {

    private AdvancedGoldenScenarios() {
    }

    // ------------------------------------------------------------------ replication

    /** One partition on brokers 0, 1, 2, stepped by hand; each step records the state. */
    private static final class Story {
        final AtomicLong clock = new AtomicLong(1_000);
        final ReplicationCluster cluster = new ReplicationCluster(3, clock::get);
        final ReplicatedPartition p;
        final List<Object> steps = new ArrayList<>();
        final List<String> acked = new ArrayList<>();
        final List<String> refused = new ArrayList<>();

        Story(int minIsr, boolean unclean) {
            p = cluster.createTopic("payments", 1, 3, minIsr, unclean, 10_000).getFirst();
        }

        void produce(Acks acks, String... values) {
            for (String v : values) {
                ProduceResult r = cluster.produce("payments", "acct-7", v, acks, -1, (short) 0, 0);
                (r.ok() ? acked : refused).add(v + (r.ok() ? "" : " (" + r.error() + ")"));
            }
            snap("produce " + String.join(",", values) + " acks=" + acks.label());
        }

        void step(String what, Runnable action) {
            action.run();
            snap(what);
        }

        void snap(String what) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("step", what);
            row.put("leader", p.leader());
            row.put("leaderEpoch", p.leaderEpoch());
            row.put("isr", p.isr());
            row.put("highWatermark", p.highWatermark());
            Map<String, Object> logs = new TreeMap<>();
            for (int b : p.replicas()) {
                logs.put(String.valueOf(b), p.log(b).values());
            }
            row.put("logs", logs);
            steps.add(row);
        }

        Map<String, Object> finish() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("steps", steps);
            out.put("acknowledged", acked);
            out.put("refused", refused);
            List<String> committed = p.offline() ? List.of()
                    : p.log(p.leader()).values().subList(0, (int) p.highWatermark());
            out.put("committedAtEnd", committed);
            out.put("lostAcknowledged", acked.stream().filter(v -> !committed.contains(v)).toList());
            out.put("uncleanElections", p.uncleanElections());
            return out;
        }
    }

    /**
     * acks=1 vs acks=all through a leader crash, and clean vs unclean election after the
     * ISR shrank to the leader alone.
     */
    static Object replication() {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Acks acks : new Acks[] {Acks.LEADER, Acks.ALL}) {
            Story s = new Story(2, false);
            s.produce(Acks.ALL, "a", "b", "c");
            s.produce(acks, "d", "e");
            s.step("broker 0 (leader) crashes", () -> s.cluster.crash(0));
            s.produce(Acks.ALL, "f");
            s.step("broker 0 restarts with its disk", () -> s.cluster.restart(0, false));
            s.step("replication round", s.cluster::replicate);
            s.step("replication round", s.cluster::replicate);
            out.put("leader_crash_acks_" + acks.label(), s.finish());
        }
        for (int minIsr : new int[] {1, 2}) {
            for (boolean unclean : new boolean[] {false, true}) {
                if (minIsr == 2 && unclean) {
                    continue;
                }
                Story s = new Story(minIsr, unclean);
                s.produce(Acks.ALL, "a", "b", "c");
                s.step("brokers 1 and 2 crash (ISR shrinks to the leader)", () -> {
                    s.cluster.crash(1);
                    s.cluster.crash(2);
                });
                s.produce(Acks.ALL, "d", "e");
                s.step("broker 1 restarts, not yet caught up", () -> s.cluster.restart(1, false));
                s.step("broker 0 (the only in-sync replica) crashes", () -> s.cluster.crash(0));
                s.produce(Acks.ALL, "f");
                s.step("broker 0 restarts with its disk", () -> s.cluster.restart(0, false));
                s.step("replication round", s.cluster::replicate);
                s.step("replication round", s.cluster::replicate);
                out.put("min_insync_" + minIsr + "_unclean_" + unclean, s.finish());
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ idempotence

    private static List<String> values(ReplicationCluster c) {
        return c.partition("t", 0).log(c.partition("t", 0).leader()).values();
    }

    /** Lost responses and reordered retries, with and without the idempotent producer. */
    static Object idempotence() {
        Map<String, Object> out = new LinkedHashMap<>();
        for (boolean idem : new boolean[] {false, true}) {
            ReplicationCluster c = new ReplicationCluster(1, () -> 0);
            c.createTopic("t", 1, 1, 1, false, 1_000);
            ProducerClient prod = new ProducerClient(c, "t", 0, Acks.LEADER, idem, 1);
            prod.send("A");
            List<String> answers = new ArrayList<>();
            Batch a = prod.dispatch().getFirst();
            answers.add(describe(prod.deliver(a, Fault.RESPONSE_LOST)));
            a = prod.dispatch().getFirst();
            answers.add(describe(prod.deliver(a, Fault.NONE)));
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("answers", answers);
            m.put("log", values(c));
            out.put("response_lost_" + (idem ? "idempotent" : "plain"), m);
        }
        for (Object[] cfg : new Object[][] {{false, 1}, {false, 2}, {true, 2}}) {
            boolean idem = (Boolean) cfg[0];
            int inFlight = (Integer) cfg[1];
            ReplicationCluster c = new ReplicationCluster(1, () -> 0);
            c.createTopic("t", 1, 1, 1, false, 1_000);
            ProducerClient prod = new ProducerClient(c, "t", 0, Acks.LEADER, idem, inFlight);
            prod.send("A");
            prod.send("B");
            List<String> wire = new ArrayList<>();
            int round = 0;
            while (prod.queued() > 0 && round++ < 10) {
                for (Batch b : prod.dispatch()) {
                    // A's first attempt is lost on the network; everything else arrives.
                    Fault f = b.value().equals("A") && b.attempts() == 1 ? Fault.REQUEST_LOST : Fault.NONE;
                    wire.add(b + " attempt " + b.attempts() + ": " + describe(prod.deliver(b, f)));
                }
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("wire", wire);
            m.put("log", values(c));
            out.put("first_request_lost_" + (idem ? "idempotent" : "plain") + "_in_flight_" + inFlight, m);
        }
        return out;
    }

    private static String describe(ProduceResult r) {
        if (!r.ok()) {
            return r.error().name();
        }
        return "offset " + r.offset() + (r.duplicate() ? " (duplicate)" : "");
    }

    // ------------------------------------------------------------------ segment indexes

    /** 30 records, 200-byte segments, an index entry every 40 bytes. */
    static Object offsetIndex() {
        PartitionLog log = new PartitionLog(new TopicPartition("clicks", 0), RetentionPolicy.keepForever(200), 40);
        for (int i = 0; i < 30; i++) {
            log.append("user-" + (i % 4), "click-" + i, 1_000 + 100L * i);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        List<Object> segments = new ArrayList<>();
        for (LogSegment s : log.segments()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("file", LogSegment.fileName(s.baseOffset(), ".log"));
            m.put("baseOffset", s.baseOffset());
            m.put("records", s.size());
            m.put("bytes", s.bytes());
            m.put("offsetIndex", s.offsetIndexEntries().stream().map(e -> e[0] + "@" + e[1]).toList());
            m.put("timeIndex", s.timeIndexEntries().stream().map(e -> e[0] + "->" + e[1]).toList());
            segments.add(m);
        }
        out.put("segments", segments);
        List<Object> lookups = new ArrayList<>();
        for (long o : new long[] {0, 7, 13, 21, 29}) {
            IndexLookup l = log.lookup(o);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("offset", o);
            m.put("file", l.segmentFile());
            m.put("indexedOffset", l.indexedOffset());
            m.put("indexedPosition", l.indexedPosition());
            m.put("position", l.position());
            m.put("recordsScanned", l.recordsScanned());
            lookups.add(m);
        }
        out.put("offsetLookups", lookups);
        Map<String, Object> times = new LinkedHashMap<>();
        for (long t : new long[] {0, 1_550, 2_000, 3_900, 4_000}) {
            var found = log.offsetForTimestamp(t);
            times.put(String.valueOf(t), found.isPresent() ? found.getAsLong() : null);
        }
        out.put("timeLookups", times);
        return out;
    }

    // ------------------------------------------------------------------ load test

    /** The deterministic simulation behind {@code make load-test}. */
    static Object loadTest() {
        Map<String, Object> out = new LinkedHashMap<>();
        ReplicationSimulation.Workload w = ReplicationSimulation.Workload.standard();
        Map<String, Object> wl = new LinkedHashMap<>();
        wl.put("ratePerSec", w.ratePerSec());
        wl.put("durationMs", w.durationMs());
        wl.put("brokers", w.brokers());
        wl.put("partitions", w.partitions());
        wl.put("keys", w.keys());
        wl.put("zipfS", w.zipfS());
        wl.put("pausesPerSecPerBroker", w.pausesPerSec());
        wl.put("pauseMs", List.of(w.pauseMinMs(), w.pauseMaxMs()));
        wl.put("crashBroker", w.crashBroker());
        wl.put("crashAtMs", w.crashAtMs());
        wl.put("detectMs", w.detectMs());
        wl.put("restartEmptyAtMs", w.restartAtMs());
        wl.put("replicaLagMs", w.replicaLagMs());
        wl.put("seed", w.seed());
        out.put("workload", wl);
        out.put("results", ReplicationSimulation.runAll().stream().map(ReplicationSimulation::toMap).toList());
        return out;
    }
}
