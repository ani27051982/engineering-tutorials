package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.messagequeue.Broker;
import com.tutorials.messagequeue.group.ConsumerGroup;
import com.tutorials.messagequeue.group.Delivery;
import com.tutorials.messagequeue.group.IllegalGenerationException;
import com.tutorials.messagequeue.group.MemberAssignment;
import com.tutorials.messagequeue.group.OffsetReset;
import com.tutorials.messagequeue.group.UnknownMemberException;
import com.tutorials.messagequeue.log.RetentionPolicy;
import com.tutorials.messagequeue.log.TopicPartition;
import com.tutorials.messagequeue.support.ManualClock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Examples 2 and 3: membership, rebalancing, positions and committed offsets.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ConsumerGroupTest {

    private final ManualClock clock = new ManualClock(Instant.parse("2026-01-01T00:00:00Z"));
    private final Broker broker = new Broker(clock);

    private ConsumerGroup group(int partitions, OffsetReset reset) {
        broker.createTopic("t", partitions, RetentionPolicy.keepForever(1 << 20));
        return broker.createGroup("g", List.of("t"), "range", Duration.ofSeconds(10), reset);
    }

    private void produceTo(int partition, int count) {
        for (int i = 0; i < count; i++) {
            broker.topic("t").partition(partition).append(null, "p" + partition + "-" + i, clock.millis());
        }
    }

    private static List<Long> offsets(List<Delivery> batch) {
        return batch.stream().map(d -> d.record().offset()).toList();
    }

    @Test
    void eachJoinRebalancesAndBumpsTheGeneration() {
        ConsumerGroup g = group(4, OffsetReset.EARLIEST);
        MemberAssignment a = g.join("c1");
        assertEquals(1, a.generation());
        assertEquals(4, a.partitions().size());
        MemberAssignment b = g.join("c2");
        assertEquals(2, b.generation());
        assertEquals(List.of(new TopicPartition("t", 2), new TopicPartition("t", 3)), b.partitions());
        assertEquals(2, g.assignment("c1").partitions().size());
        assertEquals(2, g.join("c2").generation(), "joining again is only a heartbeat");
        assertEquals(List.of("c1", "c2"), g.members());
    }

    @Test
    void pollAdvancesThePositionButOnlyCommitMakesItDurable() {
        ConsumerGroup g = group(1, OffsetReset.EARLIEST);
        produceTo(0, 5);
        int gen = g.join("c1").generation();
        assertEquals(List.of(0L, 1L, 2L), offsets(g.poll("c1", gen, 3)));
        assertTrue(g.committed(new TopicPartition("t", 0)).isEmpty());
        assertEquals(Map.of(new TopicPartition("t", 0), 3L), g.commit("c1", gen));
        assertEquals(3, g.committed(new TopicPartition("t", 0)).getAsLong());
        assertEquals(List.of(3L, 4L), offsets(g.poll("c1", gen, 10)));
        assertTrue(g.poll("c1", gen, 10).isEmpty());
        assertEquals(2, g.lag(new TopicPartition("t", 0)), "lag counts from the committed offset");
    }

    @Test
    void aPartitionThatChangesOwnerRestartsAtTheCommittedOffset() {
        ConsumerGroup g = group(2, OffsetReset.EARLIEST);
        produceTo(1, 4);
        int gen = g.join("c1").generation();
        g.poll("c1", gen, 2);           // reads t-1 offsets 0, 1 (t-0 is empty)
        g.commit("c1", gen);            // t-1 committed at 2
        g.poll("c1", gen, 10);          // reads 2, 3 but crashes before committing
        int gen2 = g.join("c2").generation(); // t-1 moves to c2
        assertEquals(List.of(2L, 3L), offsets(g.poll("c2", gen2, 10)), "uncommitted records are redelivered");
    }

    @Test
    void staleGenerationIsFenced() {
        ConsumerGroup g = group(2, OffsetReset.EARLIEST);
        int old = g.join("c1").generation();
        g.join("c2");
        IllegalGenerationException e = assertThrows(IllegalGenerationException.class, () -> g.poll("c1", old, 1));
        assertEquals(2, e.currentGeneration());
        assertThrows(IllegalGenerationException.class, () -> g.commit("c1", old));
        assertThrows(IllegalGenerationException.class, () -> g.heartbeat("c1", old));
    }

    @Test
    void silentMembersAreExpiredAfterTheSessionTimeout() {
        ConsumerGroup g = group(2, OffsetReset.EARLIEST);
        g.join("c1");
        clock.advance(Duration.ofSeconds(6));
        int gen = g.join("c2").generation();
        clock.advance(Duration.ofSeconds(5)); // c1 silent for 11 s, c2 for 5 s
        assertEquals(List.of("c1"), g.expireMembers());
        assertEquals(gen + 1, g.generation());
        assertEquals(2, g.assignment("c2").partitions().size());
        assertThrows(UnknownMemberException.class, () -> g.assignment("c1"));
    }

    @Test
    void heartbeatsKeepAMemberAlive() {
        ConsumerGroup g = group(1, OffsetReset.EARLIEST);
        int gen = g.join("c1").generation();
        for (int i = 0; i < 5; i++) {
            clock.advance(Duration.ofSeconds(8));
            g.heartbeat("c1", gen);
        }
        assertEquals(List.of("c1"), g.members());
    }

    @Test
    void leavingHandsPartitionsToTheRest() {
        ConsumerGroup g = group(3, OffsetReset.EARLIEST);
        g.join("c1");
        g.join("c2");
        g.leave("c1");
        assertEquals(3, g.assignment("c2").partitions().size());
        assertThrows(UnknownMemberException.class, () -> g.leave("c1"));
    }

    @Test
    void latestResetSkipsExistingRecords() {
        ConsumerGroup g = group(1, OffsetReset.LATEST);
        produceTo(0, 3);
        int gen = g.join("c1").generation();
        assertTrue(g.poll("c1", gen, 10).isEmpty());
        produceTo(0, 1);
        assertEquals(List.of(3L), offsets(g.poll("c1", gen, 10)));
    }

    @Test
    void explicitCommitsAreValidated() {
        ConsumerGroup g = group(2, OffsetReset.EARLIEST);
        produceTo(0, 2);
        g.join("c1");
        int gen = g.join("c2").generation();
        TopicPartition p0 = new TopicPartition("t", 0);
        g.commit("c1", gen, Map.of(p0, 1L));
        assertEquals(1, g.committed(p0).getAsLong());
        assertThrows(IllegalArgumentException.class, () -> g.commit("c2", gen, Map.of(p0, 1L)), "not the owner");
        assertThrows(IllegalArgumentException.class, () -> g.commit("c1", gen, Map.of(p0, 3L)), "beyond the end");
        assertThrows(IllegalArgumentException.class, () -> g.poll("c1", gen, 0));
        assertThrows(IllegalArgumentException.class, () -> g.join(" "));
    }

    @Test
    void groupsNeedExistingTopicsAndUniqueNames() {
        group(1, OffsetReset.EARLIEST);
        assertThrows(NoSuchElementException.class,
                () -> broker.createGroup("g2", List.of("nope"), "range", Duration.ofSeconds(1), OffsetReset.EARLIEST));
        assertThrows(IllegalStateException.class,
                () -> broker.createGroup("g", List.of("t"), "range", Duration.ofSeconds(1), OffsetReset.EARLIEST));
        assertThrows(IllegalArgumentException.class,
                () -> broker.createGroup("g3", List.of(), "range", Duration.ofSeconds(1), OffsetReset.EARLIEST));
    }
}
