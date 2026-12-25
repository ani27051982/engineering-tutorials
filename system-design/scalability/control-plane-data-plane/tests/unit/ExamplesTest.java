package unit;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.controlplane.data.MemoryDisk;
import com.tutorials.controlplane.examples.CarelessStore;
import com.tutorials.controlplane.examples.Examples;
import com.tutorials.controlplane.examples.Tables;
import com.tutorials.controlplane.sim.Capacity;
import com.tutorials.controlplane.sim.LoadTestMain;
import com.tutorials.controlplane.store.MemoryObjectStore;
import com.tutorials.controlplane.store.StoreException;
import com.tutorials.controlplane.support.VirtualClock;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The tools around the examples. Their results are compared with the golden files elsewhere.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ExamplesTest {

    @Test
    void aClaimThatDoesNotHoldStopsTheRun() {
        assertDoesNotThrow(() -> Examples.claim(true, "x"));
        assertTrue(assertThrows(IllegalStateException.class, () -> Examples.claim(false, "nobody fails"))
                .getMessage().endsWith("nobody fails"));
        assertEquals(33.3, Examples.percent(1, 3));
        assertThrows(UncheckedIOException.class, () -> Examples.sure(() -> {
            throw new IOException("no disk");
        }));
    }

    @Test
    void aRealRunWithAProblemIsAFailure() {
        assertTrue(assertThrows(IllegalStateException.class, () -> LoadTestMain.describe(Map.of("problems",
                List.of("a read got 500")))).getMessage().contains("a read got 500"));
    }

    @Test
    void tablesAreMarkdown() {
        List<String> plan = Tables.of("capacity", Capacity.run());
        assertEquals("|  | 1x | 10x | 100x |", plan.getFirst());
        assertTrue(plan.contains("| Customers | 10,000 | 100,000 | 1,000,000 |"), plan.toString());
        assertThrows(IllegalArgumentException.class, () -> Tables.of("nothing", Map.of()));
        assertThrows(IllegalArgumentException.class, () -> Tables.of("capacity", Map.of("plans", List.of(Map.of(
                "level", "1x")))), "a missing number is a mistake and not an empty cell");
    }

    @Test
    void theCarelessStoreForgetsToCompare() throws StoreException {
        MemoryObjectStore real = new MemoryObjectStore();
        CarelessStore store = new CarelessStore(real);
        store.put("a", new byte[] {1});
        assertTrue(store.putIf("a", new byte[] {2}, "a wrong tag"));
        assertEquals(2, store.get("a").orElseThrow().bytes()[0]);
        assertEquals(List.of("a"), store.list(""));
        store.delete("a");
        assertEquals(List.of(), real.list(""));
    }

    @Test
    void aDiskInMemoryTakesTimeAndFillsUp() throws IOException {
        VirtualClock clock = new VirtualClock(0);
        MemoryDisk disk = new MemoryDisk(clock, 5);
        disk.save("a", new byte[] {1, 2, 3});
        disk.damage("a");
        assertEquals(3, disk.load("a", 9).orElseThrow()[1]);
        assertEquals(10, clock.nowMs());
        disk.setFull(true);
        assertThrows(IOException.class, () -> disk.save("a", new byte[1]));
    }
}
