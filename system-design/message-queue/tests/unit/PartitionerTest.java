package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.messagequeue.log.Partitioner;
import com.tutorials.messagequeue.log.RecordMetadata;
import com.tutorials.messagequeue.log.RetentionPolicy;
import com.tutorials.messagequeue.log.Topic;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Example 1: key-based partitioning and per-key ordering.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class PartitionerTest {

    @Test
    void sameKeyAlwaysMapsToTheSamePartition() {
        Partitioner p = new Partitioner();
        int first = p.partition("user-42", 6);
        for (int i = 0; i < 20; i++) {
            assertEquals(first, p.partition("user-42", 6));
        }
        assertEquals(first, Partitioner.forKey("user-42", 6));
    }

    @Test
    void keysSpreadOverAllPartitions() {
        int[] counts = new int[4];
        for (int i = 0; i < 1_000; i++) {
            counts[Partitioner.forKey("key-" + i, 4)]++;
        }
        for (int c : counts) {
            assertTrue(c > 200 && c < 300, "roughly a quarter each, got " + c);
        }
    }

    @Test
    void recordsWithoutKeyAreSpreadRoundRobin() {
        Partitioner p = new Partitioner();
        List<Integer> got = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            got.add(p.partition(null, 3));
        }
        assertEquals(List.of(0, 1, 2, 0, 1, 2), got);
    }

    @Test
    void murmur2IsDeterministicAndHandlesEveryTailLength() {
        // Lengths 0..7 exercise the 0-3 leftover bytes after the 4-byte blocks.
        for (int len = 0; len < 8; len++) {
            byte[] data = "abcdefg".substring(0, len).getBytes(StandardCharsets.UTF_8);
            assertEquals(Partitioner.murmur2(data), Partitioner.murmur2(data.clone()));
        }
        assertTrue(Partitioner.murmur2("a".getBytes(StandardCharsets.UTF_8))
                != Partitioner.murmur2("b".getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void sameKeyRecordsStayInOrderInsideTheirPartition() {
        Topic topic = new Topic("orders", 3, RetentionPolicy.keepForever(1 << 20));
        List<RecordMetadata> ada = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            ada.add(topic.append("ada", "step-" + i, i));
            topic.append("bob", "noise-" + i, i);
        }
        int partition = ada.getFirst().partition().partition();
        assertTrue(ada.stream().allMatch(m -> m.partition().partition() == partition));
        var values = topic.partition(partition).read(0, 100).stream()
                .filter(r -> "ada".equals(r.key())).map(r -> r.value()).toList();
        assertEquals(List.of("step-0", "step-1", "step-2", "step-3", "step-4"), values);
    }

    @Test
    void invalidArgumentsAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> new Partitioner().partition("k", 0));
        assertThrows(IllegalArgumentException.class, () -> new Topic("bad name", 1, RetentionPolicy.keepForever(1)));
        assertThrows(IllegalArgumentException.class, () -> new Topic("t", 0, RetentionPolicy.keepForever(1)));
        Topic t = new Topic("t", 2, RetentionPolicy.keepForever(1));
        assertThrows(IllegalArgumentException.class, () -> t.partition(2));
    }
}
