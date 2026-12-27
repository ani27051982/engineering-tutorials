package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.kafka.consumer.Assignor;
import com.tutorials.kafka.consumer.GroupCoordinator;
import com.tutorials.kafka.consumer.OffsetStore;
import com.tutorials.kafka.core.TopicPartition;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Assignors and the group coordinator.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ConsumerTest {

    private static final long SEC = 1_000_000;

    static List<TopicPartition> parts(String topic, int n) {
        List<TopicPartition> out = new ArrayList<>();
        for (int p = 0; p < n; p++) {
            out.add(new TopicPartition(topic, p));
        }
        return out;
    }

    private static void assertCoversEachOnce(Map<String, List<TopicPartition>> a, List<TopicPartition> all) {
        Set<TopicPartition> seen = new HashSet<>();
        a.values().forEach(l -> l.forEach(tp -> assertTrue(seen.add(tp), tp + " assigned twice")));
        assertEquals(new HashSet<>(all), seen);
    }

    @Test
    void rangeIsLopsidedAcrossTopicsAndRoundRobinIsNot() {
        List<TopicPartition> two = new ArrayList<>(parts("a", 3));
        two.addAll(parts("b", 3));
        Map<String, List<TopicPartition>> range = Assignor.named("range").assign(List.of("c0", "c1"), two, Map.of());
        assertCoversEachOnce(range, two);
        assertEquals(4, range.get("c0").size());
        assertEquals(2, range.get("c1").size());
        Map<String, List<TopicPartition>> rr = Assignor.named("roundrobin").assign(List.of("c0", "c1"), two, Map.of());
        assertCoversEachOnce(rr, two);
        assertEquals(3, rr.get("c0").size());
    }

    @Test
    void cooperativeStickyKeepsOwnedPartitionsAndBalances() {
        List<TopicPartition> all = parts("e", 12);
        Assignor a = Assignor.named("cooperative-sticky");
        Map<String, List<TopicPartition>> four = a.assign(List.of("c0", "c1", "c2", "c3"), all, Map.of());
        assertCoversEachOnce(four, all);
        Map<String, List<TopicPartition>> five = a.assign(List.of("c0", "c1", "c2", "c3", "c4"), all, four);
        assertCoversEachOnce(five, all);
        int moved = 0;
        for (String m : List.of("c0", "c1", "c2", "c3")) {
            assertTrue(four.get(m).containsAll(five.get(m)), m + " only gives partitions away");
            moved += four.get(m).size() - five.get(m).size();
        }
        assertEquals(2, moved);
        for (List<TopicPartition> l : five.values()) {
            assertTrue(l.size() == 2 || l.size() == 3);
        }
    }

    private static GroupCoordinator coordinator(GroupCoordinator.Protocol protocol, String assignor) {
        return new GroupCoordinator("g", Assignor.named(assignor), protocol, 10 * SEC, 30 * SEC,
                () -> parts("e", 6), new OffsetStore());
    }

    @Test
    void aRoundCompletesWhenEveryMemberHasJoined() {
        GroupCoordinator c = coordinator(GroupCoordinator.Protocol.EAGER, "range");
        assertNotNull(c.join("a", List.of(), 0));
        assertEquals(6, c.assignment("a").size());
        assertNull(c.join("b", List.of(), SEC), "a is still consuming and has not rejoined");
        assertEquals(GroupCoordinator.Heartbeat.REBALANCE_IN_PROGRESS, c.heartbeat("a", SEC));
        GroupCoordinator.Round r = c.join("a", List.of(), SEC);
        assertNotNull(r);
        assertEquals(2, r.generation());
        assertEquals(3, c.assignment("a").size());
        assertEquals(3, c.assignment("b").size());
    }

    @Test
    void cooperativeWithholdsAMovingPartitionUntilItsOwnerGivesItUp() {
        GroupCoordinator c = coordinator(GroupCoordinator.Protocol.COOPERATIVE, "cooperative-sticky");
        c.join("a", List.of(), 0);
        List<TopicPartition> owned = c.assignment("a");
        c.join("b", List.of(), SEC);
        GroupCoordinator.Round first = c.join("a", owned, SEC);
        assertNotNull(first);
        assertEquals(3, first.moved());
        assertEquals(List.of(), c.assignment("b"), "nothing for b until a revokes");
        assertEquals(3, c.assignment("a").size(), "a keeps three and revokes three");
        c.join("a", c.assignment("a"), 2 * SEC); // a rejoins after revoking
        GroupCoordinator.Round second = c.join("b", List.of(), 2 * SEC);
        assertNotNull(second);
        assertEquals(0, second.moved());
        assertEquals(3, c.assignment("b").size());
    }

    @Test
    void aSilentMemberExpiresAfterTheSessionTimeout() {
        GroupCoordinator c = coordinator(GroupCoordinator.Protocol.EAGER, "range");
        c.join("a", List.of(), 0);
        c.join("b", List.of(), 0);
        c.join("a", List.of(), 0);
        c.heartbeat("a", 9 * SEC);
        c.expire(9 * SEC);
        assertEquals(List.of("a", "b"), c.members());
        c.expire(11 * SEC);
        assertEquals(List.of("a"), c.members());
        assertEquals(1, c.expiredMembers());
        assertEquals(GroupCoordinator.Heartbeat.UNKNOWN_MEMBER, c.heartbeat("b", 11 * SEC));
    }

    @Test
    void commitsFromANonOwnerAreRefused() {
        GroupCoordinator c = coordinator(GroupCoordinator.Protocol.EAGER, "range");
        c.join("a", List.of(), 0);
        TopicPartition tp = c.assignment("a").get(0);
        Map<TopicPartition, Long> commit = new TreeMap<>(Map.of(tp, 10L));
        assertTrue(c.commit("a", commit, 0));
        assertEquals(10, c.committed(tp));
        assertFalse(c.commit("ghost", commit, 0));
        assertEquals(1, c.refusedCommits());
        assertEquals(10, c.committed(tp));
    }

    @Test
    void anEagerRoundTakesTheRightToCommitFromTheOldOwner() {
        GroupCoordinator c = coordinator(GroupCoordinator.Protocol.EAGER, "range");
        c.join("a", List.of(), 0);
        List<TopicPartition> all = c.assignment("a");
        c.join("b", List.of(), 0);
        c.join("a", all, 0); // a client that reports what it had
        TopicPartition movedToB = c.assignment("b").get(0);
        assertTrue(c.commit("b", Map.of(movedToB, 4L), SEC));
        assertFalse(c.commit("a", Map.of(movedToB, 1L), SEC));
        assertEquals(4, c.committed(movedToB));
        assertTrue(c.commit("a", Map.of(c.assignment("a").get(0), 2L), SEC));
    }

    @Test
    void movedCountsChangesOfOwnerAndNotTheFirstAssignment() {
        GroupCoordinator c = coordinator(GroupCoordinator.Protocol.EAGER, "range");
        assertEquals(0, c.join("a", List.of(), 0).moved());
        c.join("b", List.of(), 0);
        assertEquals(3, c.join("a", List.of(), 0).moved());
        assertEquals(3, c.partitionsMoved());
        c.leave("a", SEC);
        assertEquals(3, c.join("b", List.of(), SEC).moved());
        assertEquals(6, c.partitionsMoved());
        for (int i = 0; i < 300; i++) {
            c.join("b", List.of(), SEC);
        }
        assertEquals(100, c.history().size(), "only the latest rounds are kept");
        assertEquals(303, c.rounds());
    }
}
