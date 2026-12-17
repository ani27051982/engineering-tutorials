package regression;

import com.tutorials.messagequeue.Broker;
import com.tutorials.messagequeue.group.ConsumerGroup;
import com.tutorials.messagequeue.group.Delivery;
import com.tutorials.messagequeue.group.OffsetReset;
import com.tutorials.messagequeue.group.RangeAssignor;
import com.tutorials.messagequeue.group.RoundRobinAssignor;
import com.tutorials.messagequeue.http.MessageQueueHttpServer;
import com.tutorials.messagequeue.log.Partitioner;
import com.tutorials.messagequeue.log.PartitionLog;
import com.tutorials.messagequeue.log.RetentionPolicy;
import com.tutorials.messagequeue.log.TopicPartition;
import com.tutorials.messagequeue.queue.ReceivedMessage;
import com.tutorials.messagequeue.queue.VisibilityQueue;
import com.tutorials.messagequeue.support.ManualClock;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Deterministic scenarios behind the golden files in {@code tests/regression/golden/}.
 *
 * <p>{@link GoldenFileGenerator} writes each scenario's output to
 * {@code golden/<name>.json} ({@code make golden}); {@link GoldenFilesTest}
 * recomputes it and compares. Everything is deterministic: the clock is a
 * {@link ManualClock} moved explicitly, ids are sequential and nothing is random.
 *
 * <p>The partitioning file doubles as a compatibility check: if the hash changed, keys
 * would silently move to other partitions and per-key ordering would break during
 * the switch.
 *
 * @author Animesh Kumar Dubey
 */
final class GoldenScenarios {

    static final Instant START = Instant.parse("2026-01-01T09:00:00Z");

    private GoldenScenarios() {
    }

    /** @return scenario name to a supplier of its JSON-able output, in a stable order */
    static Map<String, Supplier<Object>> all() {
        Map<String, Supplier<Object>> scenarios = new LinkedHashMap<>();
        scenarios.put("partitioning", GoldenScenarios::partitioning);
        scenarios.put("assignment", GoldenScenarios::assignment);
        scenarios.put("redelivery", GoldenScenarios::redelivery);
        scenarios.put("retention", GoldenScenarios::retention);
        scenarios.put("visibility_queue", GoldenScenarios::visibilityQueue);
        // Going deeper: replication, idempotent producer, segment indexes, load simulation.
        scenarios.put("replication", AdvancedGoldenScenarios::replication);
        scenarios.put("idempotence", AdvancedGoldenScenarios::idempotence);
        scenarios.put("offset_index", AdvancedGoldenScenarios::offsetIndex);
        scenarios.put("load_test", AdvancedGoldenScenarios::loadTest);
        return scenarios;
    }

    /** Which partition each key lands in, for two partition counts, plus unkeyed round robin. */
    static Object partitioning() {
        Map<String, Object> out = new LinkedHashMap<>();
        List<String> keys = List.of("user-1", "user-2", "user-3", "user-4", "user-5", "user-6", "user-7", "user-8");
        Map<String, Object> hashes = new LinkedHashMap<>();
        for (String k : keys) {
            hashes.put(k, Partitioner.murmur2(k.getBytes(StandardCharsets.UTF_8)));
        }
        out.put("murmur2", hashes);
        for (int partitions : new int[] {3, 6}) {
            Map<String, Object> m = new LinkedHashMap<>();
            for (String k : keys) {
                m.put(k, Partitioner.forKey(k, partitions));
            }
            out.put("partitions_" + partitions, m);
        }
        Partitioner p = new Partitioner();
        List<Integer> unkeyed = new ArrayList<>();
        for (int i = 0; i < 7; i++) {
            unkeyed.add(p.partition(null, 3));
        }
        out.put("unkeyed_3", unkeyed);
        // How many of 1000 keys move when a topic grows from 3 to 4 partitions.
        int moved = 0;
        for (int i = 0; i < 1000; i++) {
            if (Partitioner.forKey("key-" + i, 3) != Partitioner.forKey("key-" + i, 4)) {
                moved++;
            }
        }
        out.put("keysMovedOf1000_3to4", moved);
        return out;
    }

    private static Map<String, Object> names(Map<String, List<TopicPartition>> a) {
        Map<String, Object> m = new LinkedHashMap<>();
        a.forEach((member, tps) -> m.put(member, tps.stream().map(Object::toString).toList()));
        return m;
    }

    /** Range vs round robin on fixed inputs, then a rebalance timeline in a live group. */
    static Object assignment() {
        Map<String, Object> out = new LinkedHashMap<>();
        record Case(String name, List<String> members, Map<String, Integer> topics) {
        }
        List<Case> cases = List.of(
                new Case("2 members, topics a:3 b:3", List.of("c1", "c2"), Map.of("a", 3, "b", 3)),
                new Case("3 members, topic t:7", List.of("c1", "c2", "c3"), Map.of("t", 7)),
                new Case("3 members, topic t:2", List.of("c1", "c2", "c3"), Map.of("t", 2)));
        List<Object> fixed = new ArrayList<>();
        for (Case c : cases) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("case", c.name());
            row.put("range", names(new RangeAssignor().assign(c.members(), c.topics())));
            row.put("roundrobin", names(new RoundRobinAssignor().assign(c.members(), c.topics())));
            fixed.add(row);
        }
        out.put("cases", fixed);

        ManualClock clock = new ManualClock(START);
        Broker broker = new Broker(clock);
        broker.createTopic("orders", 6, RetentionPolicy.keepForever(1 << 20));
        ConsumerGroup g = broker.createGroup("billing", List.of("orders"), "range", Duration.ofSeconds(10),
                OffsetReset.EARLIEST);
        List<Object> timeline = new ArrayList<>();
        Map<TopicPartition, String> before = new HashMap<>();
        String[][] steps = {{"join", "c1"}, {"join", "c2"}, {"join", "c3"}, {"leave", "c2"}, {"crash", "c1"}};
        for (String[] step : steps) {
            switch (step[0]) {
                case "join" -> g.join(step[1]);
                case "leave" -> g.leave(step[1]);
                default -> {
                    // c1 stops heartbeating; c3 keeps going until the session timeout passes.
                    clock.advance(Duration.ofSeconds(6));
                    g.heartbeat("c3", g.generation());
                    clock.advance(Duration.ofSeconds(5));
                    g.expireMembers();
                }
            }
            Map<TopicPartition, String> after = new HashMap<>();
            g.currentAssignment().forEach((m, tps) -> tps.forEach(tp -> after.put(tp, m)));
            long moved = after.entrySet().stream()
                    .filter(e -> before.containsKey(e.getKey()) && !before.get(e.getKey()).equals(e.getValue()))
                    .count();
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("event", step[0] + " " + step[1]);
            row.put("generation", g.generation());
            row.put("assignment", names(g.currentAssignment()));
            row.put("partitionsMoved", moved);
            timeline.add(row);
            before.clear();
            before.putAll(after);
        }
        out.put("rebalanceTimeline", timeline);
        return out;
    }

    /** At-least-once: a consumer crashes between processing and committing; the survivor re-reads. */
    static Object redelivery() {
        ManualClock clock = new ManualClock(START);
        Broker broker = new Broker(clock);
        broker.createTopic("payments", 1, RetentionPolicy.keepForever(1 << 20));
        for (int i = 0; i < 10; i++) {
            broker.produce("payments", "acct-" + (i % 3), "event-" + i);
        }
        ConsumerGroup g = broker.createGroup("ledger", List.of("payments"), "range", Duration.ofSeconds(10),
                OffsetReset.EARLIEST);
        List<Object> log = new ArrayList<>();
        Map<String, Integer> deliveries = new LinkedHashMap<>();
        g.join("c1");
        g.join("c2"); // owns nothing: one partition, two members
        String[][] script = {{"c1", "poll", "4"}, {"c1", "commit"}, {"c1", "poll", "3"}, {"c1", "crash"},
            {"c2", "poll", "10"}, {"c2", "commit"}};
        for (String[] s : script) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("member", s[0]);
            row.put("action", s[1]);
            switch (s[1]) {
                case "poll" -> {
                    int generation = g.assignment(s[0]).generation();
                    List<Delivery> batch = g.poll(s[0], generation, Integer.parseInt(s[2]));
                    row.put("offsets", batch.stream().map(d -> d.record().offset()).toList());
                    batch.forEach(d -> deliveries.merge(d.record().value(), 1, Integer::sum));
                }
                case "commit" -> row.put("committed", g.commit(s[0], g.assignment(s[0]).generation())
                        .values().stream().toList());
                default -> {
                    // c1 goes silent; c2 heartbeats, so only c1 passes the 10 s session timeout.
                    clock.advance(Duration.ofSeconds(6));
                    g.heartbeat("c2", g.generation());
                    clock.advance(Duration.ofSeconds(5));
                    row.put("expired", g.expireMembers());
                    row.put("generation", g.generation());
                }
            }
            log.add(row);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("steps", log);
        out.put("deliveriesPerRecord", deliveries);
        out.put("duplicates", deliveries.values().stream().filter(n -> n > 1).count());
        out.put("finalCommitted", g.committed(new TopicPartition("payments", 0)).getAsLong());
        return out;
    }

    /** Segments, start offsets and bytes as records arrive and retention runs. */
    static Object retention() {
        Map<String, Object> out = new LinkedHashMap<>();
        // 20-byte segments hold three 6-byte records ("evt-NN"): 18 bytes, a fourth would make 24.
        record Setup(String name, RetentionPolicy policy) {
        }
        for (Setup setup : List.of(new Setup("by_size", new RetentionPolicy(20, 40, RetentionPolicy.UNLIMITED)),
                new Setup("by_age", new RetentionPolicy(20, RetentionPolicy.UNLIMITED, 45_000)))) {
            ManualClock clock = new ManualClock(START);
            Broker broker = new Broker(clock);
            broker.createTopic("logs", 1, setup.policy());
            PartitionLog log = broker.topic("logs").partition(0);
            List<Object> phases = new ArrayList<>();
            for (int i = 0; i < 14; i++) {
                broker.produce("logs", null, String.format("evt-%02d", i));
                clock.advance(Duration.ofSeconds(10));
                if (i % 7 == 6) {
                    Map<String, Object> before = MessageQueueHttpServer.partitionJson(log);
                    int deleted = broker.applyRetention();
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("afterRecords", i + 1);
                    row.put("clockSeconds", Duration.between(START, clock.instant()).toSeconds());
                    row.put("before", before);
                    row.put("segmentsDeleted", deleted);
                    row.put("after", MessageQueueHttpServer.partitionJson(log));
                    phases.add(row);
                }
            }
            out.put(setup.name(), phases);
        }
        return out;
    }

    /** An SQS-style timeline: leases, a crash, a stale delete and a poison message. */
    static Object visibilityQueue() {
        ManualClock clock = new ManualClock(START);
        Broker broker = new Broker(clock);
        VisibilityQueue q = broker.createQueue("thumbnails", Duration.ofSeconds(30), 3);
        List<Object> events = new ArrayList<>();
        q.send("img-ok");
        q.send("img-corrupt");
        q.send("img-slow");
        Map<String, String> latest = new HashMap<>();
        Map<String, String> first = new HashMap<>();
        // Each step: seconds since start, action. "img-slow"'s worker takes 35 s, longer
        // than the 30 s lease; "img-corrupt" fails every time.
        Object[][] script = {
            {0, "receive"}, {10, "delete img-ok"}, {31, "receive"}, {35, "delete-stale img-slow"},
            {36, "delete img-slow"}, {62, "receive"}, {93, "receive"}, {93, "dlq receive"}};
        for (Object[] s : script) {
            long at = ((Integer) s[0]).longValue();
            clock.advance(Duration.ofSeconds(at).minus(Duration.between(START, clock.instant())));
            String action = (String) s[1];
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("t", at);
            row.put("action", action);
            if (action.startsWith("delete")) {
                String body = action.substring(action.indexOf(' ') + 1);
                String handle = action.startsWith("delete-stale") ? first.get(body) : latest.get(body);
                row.put("receiptHandle", handle);
                row.put("deleted", q.delete(handle));
            } else {
                VisibilityQueue target = action.startsWith("dlq") ? broker.queue("thumbnails-dlq") : q;
                List<ReceivedMessage> got = target.receive(10);
                for (ReceivedMessage m : got) {
                    latest.put(m.body(), m.receiptHandle());
                    first.putIfAbsent(m.body(), m.receiptHandle());
                }
                row.put("received", got.stream().map(m -> m.body() + " (receive " + m.receiveCount() + ", "
                        + m.receiptHandle() + ")").toList());
            }
            var st = q.stats();
            row.put("visible", st.visible());
            row.put("inFlight", st.inFlight());
            row.put("movedToDeadLetter", st.movedToDeadLetter());
            events.add(row);
        }
        return events;
    }
}
