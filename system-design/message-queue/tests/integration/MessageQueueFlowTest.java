package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.messagequeue.Broker;
import com.tutorials.messagequeue.group.ConsumerGroup;
import com.tutorials.messagequeue.group.Delivery;
import com.tutorials.messagequeue.group.OffsetReset;
import com.tutorials.messagequeue.log.RetentionPolicy;
import com.tutorials.messagequeue.log.TopicPartition;
import com.tutorials.messagequeue.queue.ReceivedMessage;
import com.tutorials.messagequeue.queue.VisibilityQueue;
import com.tutorials.messagequeue.support.ManualClock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The examples together: producers, a partitioned topic, a consumer group,
 * retention and a queue.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class MessageQueueFlowTest {

    private final ManualClock clock = new ManualClock(Instant.parse("2026-03-01T00:00:00Z"));
    private final Broker broker = new Broker(clock);

    /** Polls and commits until every member gets an empty batch; returns values in delivery order. */
    private static List<String> drain(ConsumerGroup g, List<String> members) {
        List<String> seen = new ArrayList<>();
        boolean progress = true;
        while (progress) {
            progress = false;
            for (String m : members) {
                int gen = g.assignment(m).generation();
                List<Delivery> batch = g.poll(m, gen, 7);
                batch.forEach(d -> seen.add(d.record().value()));
                g.commit(m, gen);
                progress |= !batch.isEmpty();
            }
        }
        return seen;
    }

    @Test
    void aGroupConsumesEveryRecordOnceAndKeepsPerKeyOrder() {
        broker.createTopic("orders", 6, RetentionPolicy.keepForever(1 << 20));
        for (int i = 0; i < 60; i++) {
            broker.produce("orders", "customer-" + (i % 10), "customer-" + (i % 10) + ":" + i);
        }
        ConsumerGroup g = broker.createGroup("billing", List.of("orders"), "roundrobin", Duration.ofSeconds(10),
                OffsetReset.EARLIEST);
        List<String> members = List.of("c1", "c2", "c3");
        members.forEach(g::join);
        List<String> seen = drain(g, members);
        assertEquals(60, seen.size());
        assertEquals(60, seen.stream().distinct().count(), "no duplicates without failures");
        Map<String, Integer> last = new HashMap<>();
        for (String v : seen) {
            String customer = v.substring(0, v.indexOf(':'));
            int n = Integer.parseInt(v.substring(v.indexOf(':') + 1));
            assertTrue(last.getOrDefault(customer, -1) < n, "per-key order broken at " + v);
            last.put(customer, n);
        }
        for (int p = 0; p < 6; p++) {
            assertEquals(0, g.lag(new TopicPartition("orders", p)));
        }
    }

    @Test
    void aCrashedConsumersUncommittedRecordsAreRedeliveredToTheSurvivor() {
        broker.createTopic("orders", 2, RetentionPolicy.keepForever(1 << 20));
        for (int i = 0; i < 10; i++) {
            broker.produce("orders", null, "r" + i); // round robin: 5 per partition
        }
        ConsumerGroup g = broker.createGroup("billing", List.of("orders"), "range", Duration.ofSeconds(10),
                OffsetReset.EARLIEST);
        g.join("c1");
        int gen = g.join("c2").generation();
        g.poll("c1", gen, 2);
        g.commit("c1", gen);                  // c1 commits orders-0 at 2
        List<Delivery> lost = g.poll("c1", gen, 2); // processes 2 more, then crashes
        clock.advance(Duration.ofSeconds(5));
        g.heartbeat("c2", gen);
        clock.advance(Duration.ofSeconds(6)); // c1 silent for 11 s
        int gen2 = g.assignment("c2").generation();
        assertEquals(gen + 1, gen2);
        List<Delivery> redo = g.poll("c2", gen2, 10).stream()
                .filter(d -> d.partition().partition() == 0).toList();
        assertEquals(List.of(2L, 3L, 4L), redo.stream().map(d -> d.record().offset()).toList());
        assertTrue(redo.stream().map(d -> d.record().value()).toList()
                .containsAll(lost.stream().map(d -> d.record().value()).toList()), "at least once");
    }

    @Test
    void retentionMovesALaggingGroupToTheOldestRemainingRecord() {
        broker.createTopic("events", 1, new RetentionPolicy(8, RetentionPolicy.UNLIMITED, 60_000));
        ConsumerGroup g = broker.createGroup("slow", List.of("events"), "range", Duration.ofMinutes(10),
                OffsetReset.EARLIEST);
        int gen = g.join("c1").generation();
        for (int i = 0; i < 6; i++) {
            broker.produce("events", null, "abcd"); // two 4-byte records per segment
            clock.advance(Duration.ofSeconds(20));
        }
        g.poll("c1", gen, 1);
        g.commit("c1", gen); // committed 1
        clock.advance(Duration.ofSeconds(30));
        assertEquals(2, broker.applyRetention());
        assertEquals(4, broker.topic("events").partition(0).logStartOffset());
        assertEquals(List.of(4L, 5L), g.poll("c1", gen, 10).stream().map(d -> d.record().offset()).toList());
        assertEquals(1, g.offsetResets());
    }

    @Test
    void queueWorkersSurviveACrashAndPoisonMessagesEndInTheDeadLetterQueue() {
        VisibilityQueue jobs = broker.createQueue("jobs", Duration.ofSeconds(30), 2);
        for (int i = 0; i < 3; i++) {
            jobs.send(i == 1 ? "poison" : "job-" + i);
        }
        List<String> done = new ArrayList<>();
        for (int round = 0; round < 5; round++) {
            for (ReceivedMessage m : jobs.receive(10)) {
                if (m.body().equals("poison")) {
                    continue; // the worker fails every time: never deleted
                }
                if (round == 0 && m.body().equals("job-2")) {
                    continue; // the worker crashed on this one; the lease will run out
                }
                done.add(m.body());
                assertTrue(jobs.delete(m.receiptHandle()));
            }
            clock.advance(Duration.ofSeconds(31));
        }
        assertEquals(List.of("job-0", "job-2"), done);
        assertEquals(1, broker.queue("jobs-dlq").stats().visible());
        assertEquals("poison", broker.queue("jobs-dlq").receive(1).getFirst().body());
        assertEquals(0, jobs.stats().visible() + jobs.stats().inFlight());
    }

    @Test
    void concurrentProducersGetUniqueOffsets() throws Exception {
        broker.createTopic("hot", 1, RetentionPolicy.keepForever(1 << 20));
        ExecutorService pool = Executors.newFixedThreadPool(8);
        CountDownLatch start = new CountDownLatch(1);
        for (int t = 0; t < 8; t++) {
            int thread = t;
            pool.submit(() -> {
                start.await();
                for (int i = 0; i < 250; i++) {
                    broker.produce("hot", "k", thread + ":" + i);
                }
                return null;
            });
        }
        start.countDown();
        pool.shutdown();
        assertTrue(pool.awaitTermination(30, TimeUnit.SECONDS));
        var records = broker.fetch("hot", 0, 0, 5_000);
        assertEquals(2_000, records.size());
        for (int i = 0; i < records.size(); i++) {
            assertEquals(i, records.get(i).offset());
        }
    }
}
