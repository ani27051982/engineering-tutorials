package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java22.preview.structuredconcurrency.StructuredConcurrencyExample;
import com.tutorials.java22.preview.structuredconcurrency.StructuredConcurrencyExample.Dashboard;
import java.util.concurrent.ExecutionException;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * Unit tests for {@link StructuredConcurrencyExample} (second PREVIEW in Java 22, JEP 462).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class StructuredConcurrencyPreviewTest {

    /** Both subtasks succeed and their results are combined. */
    @Test
    void bothSubtasksSucceed() throws Exception {
        assertEquals(new Dashboard("user-3", 6), StructuredConcurrencyExample.loadDashboard(3));
    }

    /** A failing subtask is rethrown by throwIfFailed, wrapped in ExecutionException. */
    @Test
    void failureIsRethrownWrapped() {
        ExecutionException e = assertThrows(ExecutionException.class,
                () -> StructuredConcurrencyExample.loadDashboard(-2));
        assertInstanceOf(IllegalArgumentException.class, e.getCause());
    }

    /** The 10-second sibling must be cancelled, so the call returns quickly. */
    @Test
    @Timeout(5)
    void failureCancelsSlowSibling() throws Exception {
        assertTrue(StructuredConcurrencyExample.statesAfterFailure()
                .startsWith("failing=FAILED slow=UNAVAILABLE"));
    }

    /** ShutdownOnSuccess returns the fastest replica and cancels the slower ones. */
    @Test
    @Timeout(5)
    void firstSuccessWins() throws Exception {
        assertEquals("replica answered after 5 ms", StructuredConcurrencyExample.fastestReplica(2000, 5, 3000));
    }
}
