package unit.preview;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java25.preview.stablevalues.StableValuesExample;
import com.tutorials.java25.preview.stablevalues.StableValuesExample.ReportService;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link StableValuesExample} (JEP 502, PREVIEW in Java 25): at-most-once
 * initialisation, also under concurrency, and the failure paths.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class StableValuesTest {

    @Test
    void computedOnFirstUseOnly() {
        ReportService service = new ReportService();
        assertFalse(service.headerReady());
        service.header();
        service.header();
        assertEquals(1, service.builds());
        assertTrue(service.headerReady());
    }

    @Test
    void firstTrySetWins() {
        assertEquals("true,false,first", StableValuesExample.firstSetWins());
    }

    @Test
    void setOrThrowOnASetValueThrows() {
        StableValue<String> value = StableValue.of("already");
        assertThrows(IllegalStateException.class, () -> value.setOrThrow("again"));
    }

    @Test
    void orElseThrowOnUnsetValueThrows() {
        assertThrows(java.util.NoSuchElementException.class, () -> StableValue.<String>of().orElseThrow());
    }

    @Test
    void memoizingSupplierRunsOnce() {
        assertEquals(1, StableValuesExample.supplierRuns(10));
    }

    @Test
    void concurrentCallersStillComputeOnce() throws Exception {
        AtomicInteger runs = new AtomicInteger();
        Supplier<String> lazy = StableValue.supplier(() -> {
            runs.incrementAndGet();
            return "x";
        });
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 100; i++) {
                executor.submit(lazy::get);
            }
        }
        assertEquals(1, runs.get());
    }

    @Test
    void stableListComputesEachIndexOnce() {
        List<Integer> computed = new ArrayList<>();
        assertEquals(List.of(4, 4, 0), StableValuesExample.squares(3, new int[] {2, 2, 0}, computed));
        assertEquals(List.of(2, 0), computed);
    }

    @Test
    void stableListIsUnmodifiableAndBounded() {
        List<Integer> list = StableValue.list(2, i -> i);
        assertThrows(UnsupportedOperationException.class, () -> list.add(3));
        assertThrows(IndexOutOfBoundsException.class, () -> list.get(2));
    }

    @Test
    void stableMapKnowsOnlyItsKeys() {
        assertEquals(6, StableValuesExample.lengthOf("stable"));
        assertThrows(NullPointerException.class, () -> StableValuesExample.lengthOf("unknown"));
    }
}
