package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java23.preview.structuredconcurrency.StructuredConcurrencyExample;
import com.tutorials.java23.preview.structuredconcurrency.StructuredConcurrencyExample.CollectingScope;
import com.tutorials.java23.preview.structuredconcurrency.StructuredConcurrencyExample.Dashboard;
import java.util.List;
import java.util.concurrent.ExecutionException;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link StructuredConcurrencyExample} (JEP 480, third PREVIEW in Java 23): the two
 * built-in policies and a custom {@code handleComplete} policy.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class StructuredConcurrencyPreviewTest {

    /** Both subtasks succeed: their results are combined. */
    @Test
    void dashboardCombinesBothResults() throws Exception {
        assertEquals(new Dashboard("user-3", 6), StructuredConcurrencyExample.loadDashboard(3));
    }

    /** One subtask fails: throwIfFailed wraps its exception in ExecutionException. */
    @Test
    void dashboardFailureIsPropagated() {
        ExecutionException e = assertThrows(ExecutionException.class, () -> StructuredConcurrencyExample.loadDashboard(-2));
        assertInstanceOf(IllegalArgumentException.class, e.getCause());
    }

    /** ShutdownOnSuccess returns the fastest answer, whatever the fork order. */
    @Test
    void fastestReplicaWins() throws Exception {
        assertEquals("replica answered after 5 ms", StructuredConcurrencyExample.fastestReplica(400, 5));
    }

    /** After a failure the sibling is cancelled: its state is UNAVAILABLE, not SUCCESS. */
    @Test
    void siblingIsCancelledAfterFailure() throws Exception {
        assertEquals("failing=FAILED slow=UNAVAILABLE exception=boom", StructuredConcurrencyExample.statesAfterFailure());
    }

    /** The custom policy keeps the successes and ignores the failures. */
    @Test
    void collectingScopeIgnoresFailures() throws Exception {
        assertEquals(List.of("server-1 ok", "server-4 ok"), StructuredConcurrencyExample.pingAll(4, -3, 1, -9));
        assertEquals(List.of(), StructuredConcurrencyExample.pingAll(-1, -2));
    }

    /**
     * Error path: reading results after forking but before join() violates the structure and
     * throws; after join() the same call works.
     */
    @Test
    void resultsBeforeJoinAreRejected() throws Exception {
        try (CollectingScope scope = new CollectingScope()) {
            scope.fork(() -> "x");
            assertThrows(IllegalStateException.class, scope::results);
            scope.join();             // also required before close(), which would throw otherwise
            assertEquals(List.of("x"), scope.results());
            assertTrue(!scope.isShutdown());
        }
    }
}
