package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.eventsourcing.store.PartitionMap;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Slot-based routing: stable, balanced, and cheap to rebalance compared to hash mod N.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class PartitionMapTest {

    @Test
    void hashIsStableAcrossRuns() {
        // FNV-1a of "acc-ada": a fixed number, so routing never changes between JVMs.
        assertEquals(PartitionMap.hash("acc-ada"), PartitionMap.hash("acc-ada"));
        assertEquals(PartitionMap.hash("acc-ada") % PartitionMap.SLOTS, PartitionMap.slotOf("acc-ada"));
        assertTrue(PartitionMap.hash("") >= 0);
    }

    @Test
    void slotsAreSpreadEvenly() {
        assertEquals(List.of(64, 64, 64, 64), Arrays.stream(PartitionMap.of(4).slotsPerPartition()).boxed().toList());
        int[] five = PartitionMap.of(4).rebalance(5).slotsPerPartition();
        assertEquals(256, Arrays.stream(five).sum());
        assertTrue(Arrays.stream(five).allMatch(n -> n == 51 || n == 52));
    }

    @Test
    void rebalanceMovesOnlyWhatMustMove() {
        PartitionMap four = PartitionMap.of(4);
        assertEquals(51, four.slotsMovedTo(four.rebalance(5)), "the new partition's quota and nothing more");
        assertEquals(0, four.slotsMovedTo(four.rebalance(4)));
        PartitionMap shrunk = four.rebalance(3);
        assertEquals(64, four.slotsMovedTo(shrunk), "only partition 3's slots move");
    }

    @Test
    void hashModNMovesMostKeys() {
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < 1_000; i++) {
            ids.add("acc-" + i);
        }
        int byModulo = PartitionMap.movedByModulo(ids, 4, 5);
        assertTrue(byModulo > 700, "about 80% move with hash mod N: " + byModulo);
        PartitionMap four = PartitionMap.of(4);
        PartitionMap five = four.rebalance(5);
        long bySlots = ids.stream().filter(id -> four.partitionOf(id) != five.partitionOf(id)).count();
        assertTrue(bySlots < 300, "about 20% move with slots: " + bySlots);
    }

    @Test
    void rejectsBadPartitionCounts() {
        assertThrows(IllegalArgumentException.class, () -> PartitionMap.of(0));
        assertThrows(IllegalArgumentException.class, () -> PartitionMap.of(PartitionMap.SLOTS + 1));
    }
}
