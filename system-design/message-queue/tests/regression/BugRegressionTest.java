package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.messagequeue.Broker;
import com.tutorials.messagequeue.group.ConsumerGroup;
import com.tutorials.messagequeue.group.Delivery;
import com.tutorials.messagequeue.group.IllegalGenerationException;
import com.tutorials.messagequeue.group.OffsetReset;
import com.tutorials.messagequeue.group.RangeAssignor;
import com.tutorials.messagequeue.group.UnknownMemberException;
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
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Named regressions: each test guards against one bug that is easy to
 * reintroduce.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class BugRegressionTest {

    private final ManualClock clock = new ManualClock(Instant.parse("2026-01-01T00:00:00Z"));
    private final Broker broker = new Broker(clock);

    /**
     * Bug: commits were accepted from any member id, so a consumer that was paused (GC,
     * network) past its session timeout woke up and committed offsets for a partition
     * that had already moved, rewinding or skipping the new owner's progress.
     */
    @Test
    void zombieMemberCannotCommitAfterRebalance() {
        broker.createTopic("t", 1, RetentionPolicy.keepForever(1 << 20));
        for (int i = 0; i < 5; i++) {
            broker.produce("t", null, "v" + i);
        }
        ConsumerGroup g = broker.createGroup("g", List.of("t"), "range", Duration.ofSeconds(10), OffsetReset.EARLIEST);
        int oldGen = g.join("zombie").generation();
        g.poll("zombie", oldGen, 2);
        clock.advance(Duration.ofSeconds(11)); // paused past the session timeout
        int gen = g.join("fresh").generation();
        g.poll("fresh", gen, 5);
        g.commit("fresh", gen);
        assertThrows(UnknownMemberException.class, () -> g.commit("zombie", oldGen), "expired");
        g.join("zombie"); // "fresh" sorts first and keeps the only partition
        assertThrows(IllegalGenerationException.class, () -> g.commit("zombie", oldGen), "a member again, but late");
        assertEquals(5, g.committed(new TopicPartition("t", 0)).getAsLong());
    }

    /**
     * Bug: a consumer that crashed and came back under the same member id within the
     * session timeout went on from its old in-memory position. What it had polled but not
     * committed was never delivered again, and the next commit hid the hole (lag 0).
     */
    @Test
    void bugAMemberThatRestartedSkippedWhatItHadNotCommitted() {
        broker.createTopic("t", 1, RetentionPolicy.keepForever(1 << 20));
        for (int i = 0; i < 5; i++) {
            broker.produce("t", null, "v" + i);
        }
        ConsumerGroup g = broker.createGroup("g", List.of("t"), "range", Duration.ofSeconds(10), OffsetReset.EARLIEST);
        int gen = g.join("c1").generation();
        g.poll("c1", gen, 1);
        g.commit("c1", gen);  // 1
        g.poll("c1", gen, 2); // offsets 1 and 2, then the process dies
        assertEquals(gen, g.join("c1").generation(), "same member, same partitions: no rebalance");
        assertEquals(List.of(1L, 2L, 3L, 4L),
                g.poll("c1", gen, 10).stream().map(d -> d.record().offset()).toList());
    }

    /**
     * Bug: every poll began at the member's first partition, so while that one always had
     * {@code max} records waiting, the member's other partitions were never read.
     */
    @Test
    void bugABusyPartitionStarvedTheOthers() {
        broker.createTopic("t", 3, RetentionPolicy.keepForever(1 << 20));
        ConsumerGroup g = broker.createGroup("g", List.of("t"), "range", Duration.ofSeconds(10), OffsetReset.EARLIEST);
        int gen = g.join("c1").generation();
        broker.topic("t").partition(1).append(null, "waiting", 0);
        broker.topic("t").partition(2).append(null, "waiting", 0);
        List<String> seen = new ArrayList<>();
        for (int round = 0; round < 4; round++) {
            for (int i = 0; i < 2; i++) {
                broker.topic("t").partition(0).append(null, "busy", 0);
            }
            g.poll("c1", gen, 2).forEach(d -> seen.add(d.partition().partition() + "@" + d.record().offset()));
        }
        assertEquals(List.of("0@0", "0@1", "1@0", "2@0", "0@2", "0@3", "0@4", "0@5"), seen);
    }

    /**
     * Bug: a huge visibility timeout overflowed to a time in the past, so the message was
     * handed to a second worker at once. SQS allows 12 hours at most.
     */
    @Test
    void bugAHugeVisibilityTimeoutHidNothing() {
        VisibilityQueue q = broker.createQueue("q", Duration.ofSeconds(30), 0);
        q.send("job");
        Duration huge = Duration.ofMillis(Long.MAX_VALUE);
        assertThrows(IllegalArgumentException.class, () -> q.receive(1, huge));
        assertThrows(IllegalArgumentException.class, () -> q.receive(1, Duration.ofMillis(-1)));
        ReceivedMessage m = q.receive(1, Duration.ofHours(12)).getFirst();
        assertThrows(IllegalArgumentException.class, () -> q.changeVisibility(m.receiptHandle(), huge));
        assertThrows(IllegalArgumentException.class, () -> broker.createQueue("r", huge, 0));
        assertTrue(q.receive(1).isEmpty(), "still leased");
        assertEquals(1, m.receiveCount(), "the refused calls did not count");
    }

    /**
     * Bug: a group whose committed offset had been deleted by retention got
     * OffsetOutOfRange on every poll and never made progress again.
     */
    @Test
    void committedOffsetDeletedByRetentionResetsInsteadOfFailingForever() {
        broker.createTopic("t", 1, new RetentionPolicy(4, 4, RetentionPolicy.UNLIMITED));
        ConsumerGroup g = broker.createGroup("g", List.of("t"), "range", Duration.ofHours(1), OffsetReset.EARLIEST);
        int gen = g.join("c").generation();
        broker.produce("t", null, "abcd");
        g.poll("c", gen, 1);
        g.commit("c", gen); // committed 1
        for (int i = 0; i < 4; i++) {
            broker.produce("t", null, "abcd"); // one record per segment
        }
        broker.applyRetention();
        g.leave("c");
        int gen2 = g.join("c").generation(); // a fresh start reads from the committed offset
        List<Delivery> batch = g.poll("c", gen2, 10);
        assertEquals(List.of(4L), batch.stream().map(d -> d.record().offset()).toList());
    }

    /**
     * Bug: the new owner of a moved partition started from offset 0 (or from the old
     * owner's in-memory position) instead of the committed offset: either reprocessing
     * the whole history or silently skipping uncommitted records.
     */
    @Test
    void movedPartitionResumesAtTheCommittedOffset() {
        broker.createTopic("t", 1, RetentionPolicy.keepForever(1 << 20));
        for (int i = 0; i < 6; i++) {
            broker.produce("t", null, "v" + i);
        }
        ConsumerGroup g = broker.createGroup("g", List.of("t"), "range", Duration.ofSeconds(10), OffsetReset.EARLIEST);
        int gen = g.join("a").generation();
        g.poll("a", gen, 3);
        g.commit("a", gen);   // 3
        g.poll("a", gen, 2);  // position 5, not committed
        g.leave("a");
        int gen2 = g.join("b").generation();
        assertEquals(3L, g.poll("b", gen2, 1).getFirst().record().offset());
    }

    /**
     * Bug: {@code Math.abs(hash) % n} returns a negative partition for
     * {@code Integer.MIN_VALUE}; masking the sign bit cannot.
     */
    @Test
    void keysWithNegativeHashMapToAValidPartition() {
        int negatives = 0;
        for (int i = 0; i < 2_000; i++) {
            String key = "k" + i;
            if (Partitioner.murmur2(key.getBytes(StandardCharsets.UTF_8)) < 0) {
                negatives++;
            }
            int p = Partitioner.forKey(key, 7);
            assertTrue(p >= 0 && p < 7, key + " -> " + p);
        }
        assertTrue(negatives > 500, "the sample must include negative hashes");
        assertTrue(Math.abs(Integer.MIN_VALUE) % 7 < 0, "the bug: abs overflows and the remainder is negative");
        assertEquals(0, (Integer.MIN_VALUE & 0x7fffffff) % 7, "the fix: masking always gives 0..n-1");
    }

    /**
     * Bug: the range assignor used {@code partitions / members} for everyone and dropped
     * the remainder, so with 7 partitions and 3 members partition 6 had no consumer.
     */
    @Test
    void rangeAssignorCoversEveryPartitionWhenTheyDoNotDivideEvenly() {
        for (int partitions = 1; partitions <= 12; partitions++) {
            for (int members = 1; members <= 5; members++) {
                List<String> ids = java.util.stream.IntStream.rangeClosed(1, members).mapToObj(i -> "c" + i).toList();
                var a = new RangeAssignor().assign(ids, Map.of("t", partitions));
                assertEquals(partitions, a.values().stream().mapToInt(List::size).sum());
                int max = a.values().stream().mapToInt(List::size).max().orElse(0);
                int min = a.values().stream().mapToInt(List::size).min().orElse(0);
                assertTrue(max - min <= 1, partitions + "/" + members);
            }
        }
    }

    /**
     * Bug: retention deleted the active segment of an idle partition, and the log end
     * offset was recomputed from the (now empty) segment list, so new records reused
     * offsets that consumers had already committed past.
     */
    @Test
    void retentionNeverDeletesTheActiveSegmentAndNeverReusesOffsets() {
        PartitionLog log = new PartitionLog(new TopicPartition("t", 0), new RetentionPolicy(8, 0, 1));
        log.append(null, "abcd", 0);
        log.append(null, "abcd", 0);
        log.append(null, "abcd", 0);
        log.applyRetention(1_000_000);
        assertEquals(List.of(2L), log.segmentBaseOffsets());
        assertEquals(3, log.append(null, "next", 1_000_000).offset());
    }

    /**
     * Bug: size retention deleted while {@code bytes > retentionBytes}, so a log just over
     * the limit lost a whole segment and dropped below the amount it promised to keep.
     */
    @Test
    void sizeRetentionKeepsAtLeastRetentionBytes() {
        PartitionLog log = new PartitionLog(new TopicPartition("t", 0), new RetentionPolicy(8, 20, -1));
        for (int i = 0; i < 6; i++) {
            log.append(null, "abcd", i); // three 8-byte segments = 24 bytes
        }
        assertEquals(0, log.applyRetention(10), "24 - 8 = 16 < 20: deleting would keep too little");
        assertEquals(24, log.bytes());
    }

    /**
     * Bug: delete accepted any receipt handle of the message, so a slow worker whose
     * lease had expired deleted the message while a second worker was still processing
     * it; if that second worker then failed, the message was lost.
     */
    @Test
    void staleReceiptHandleCannotDeleteARedeliveredMessage() {
        VisibilityQueue q = broker.createQueue("q", Duration.ofSeconds(30), 0);
        q.send("job");
        ReceivedMessage slow = q.receive(1).getFirst();
        clock.advance(Duration.ofSeconds(31));
        ReceivedMessage second = q.receive(1).getFirst();
        assertFalse(q.delete(slow.receiptHandle()));
        assertEquals(1, q.stats().inFlight(), "still leased to the second worker");
        assertTrue(q.delete(second.receiptHandle()));
    }

    /**
     * Bug: the receive count was checked with {@code >} instead of {@code >=}, so a poison
     * message got one extra attempt, or (without a check at all) cycled forever and
     * starved the queue.
     */
    @Test
    void poisonMessageMovesToTheDeadLetterQueueAfterExactlyMaxReceives() {
        VisibilityQueue q = broker.createQueue("q", Duration.ofSeconds(1), 2);
        q.send("poison");
        assertEquals(1, q.receive(1).getFirst().receiveCount());
        clock.advance(Duration.ofSeconds(1));
        assertEquals(2, q.receive(1).getFirst().receiveCount());
        clock.advance(Duration.ofSeconds(1));
        assertTrue(q.receive(1).isEmpty());
        assertEquals(1, broker.queue("q-dlq").stats().visible());
    }

    /**
     * Bug: a stale generation was only checked on commit, so a zombie could still poll
     * and advance positions for partitions it no longer owned.
     */
    @Test
    void stalePollIsRejectedToo() {
        broker.createTopic("t", 2, RetentionPolicy.keepForever(1 << 20));
        ConsumerGroup g = broker.createGroup("g", List.of("t"), "roundrobin", Duration.ofSeconds(10),
                OffsetReset.EARLIEST);
        int gen = g.join("a").generation();
        g.join("b");
        assertThrows(IllegalGenerationException.class, () -> g.poll("a", gen, 1));
    }
}
