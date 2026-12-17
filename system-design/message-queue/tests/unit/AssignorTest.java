package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tutorials.messagequeue.group.Assignor;
import com.tutorials.messagequeue.group.RangeAssignor;
import com.tutorials.messagequeue.group.RoundRobinAssignor;
import com.tutorials.messagequeue.log.TopicPartition;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Example 2: range and round-robin partition assignment.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class AssignorTest {

    private static Map<String, String> names(Map<String, List<TopicPartition>> a) {
        return a.entrySet().stream().collect(Collectors.toMap(Map.Entry::getKey,
                e -> e.getValue().stream().map(Object::toString).collect(Collectors.joining(","))));
    }

    @Test
    void rangeGivesConsecutiveBlocksAndExtrasToTheFirstMembers() {
        var a = new RangeAssignor().assign(List.of("c3", "c1", "c2"), Map.of("t", 7));
        assertEquals(Map.of("c1", "t-0,t-1,t-2", "c2", "t-3,t-4", "c3", "t-5,t-6"), names(a));
    }

    @Test
    void rangeImbalanceAddsUpAcrossTopics() {
        var a = new RangeAssignor().assign(List.of("c1", "c2"), Map.of("a", 3, "b", 3));
        assertEquals(4, a.get("c1").size());
        assertEquals(2, a.get("c2").size());
        assertEquals(Map.of("c1", "a-0,a-1,b-0,b-1", "c2", "a-2,b-2"), names(a));
    }

    @Test
    void roundRobinDealsPartitionsLikeCards() {
        var a = new RoundRobinAssignor().assign(List.of("c2", "c1"), Map.of("a", 3, "b", 3));
        assertEquals(Map.of("c1", "a-0,a-2,b-1", "c2", "a-1,b-0,b-2"), names(a));
    }

    @Test
    void membersBeyondThePartitionCountSitIdle() {
        for (Assignor assignor : List.of(new RangeAssignor(), new RoundRobinAssignor())) {
            var a = assignor.assign(List.of("c1", "c2", "c3"), Map.of("t", 2));
            assertEquals(List.of(), a.get("c3"), assignor.name());
            assertEquals(2, a.values().stream().mapToInt(List::size).sum());
        }
    }

    @Test
    void noMembersMeansNoAssignment() {
        assertEquals(Map.of(), new RangeAssignor().assign(List.of(), Map.of("t", 3)));
        assertEquals(Map.of(), new RoundRobinAssignor().assign(List.of(), Map.of("t", 3)));
    }

    @Test
    void assignorsAreLookedUpByName() {
        assertEquals("range", Assignor.named("range").name());
        assertEquals("roundrobin", Assignor.named("roundrobin").name());
        assertThrows(IllegalArgumentException.class, () -> Assignor.named("sticky"));
    }
}
