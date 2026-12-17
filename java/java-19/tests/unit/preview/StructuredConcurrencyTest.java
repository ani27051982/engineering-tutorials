package unit.preview;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import com.tutorials.java19.incubator.structuredconcurrency.StructuredConcurrency;
import com.tutorials.java19.incubator.structuredconcurrency.StructuredConcurrency.Dashboard;
import java.time.Duration;
import java.util.concurrent.ExecutionException;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link StructuredConcurrency} (JEP 428, incubator in Java 19). Lives in the
 * preview test package because the subtasks run on virtual threads (a preview API in 19), so
 * it needs JDK 19 with the enable-preview and add-modules flags and only runs in CI.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class StructuredConcurrencyTest {

    @Test
    void bothSubtasksContributeToTheResult() throws Exception {
        assertEquals(new Dashboard("user-21", 42), StructuredConcurrency.dashboard(21));
    }

    @Test
    void aFailingSubtaskFailsTheWholeScope() {
        // Error path: the subtask's exception arrives as the cause of an ExecutionException.
        ExecutionException e = assertThrows(ExecutionException.class, () -> StructuredConcurrency.dashboard(-1));
        assertInstanceOf(IllegalArgumentException.class, e.getCause());
        assertEquals("no user -1", e.getCause().getMessage());
    }

    @Test
    void failureIsDescribedForTheDemo() throws Exception {
        assertEquals("ExecutionException caused by IllegalArgumentException: no user -1",
                StructuredConcurrency.failingDashboard());
    }

    @Test
    void shutdownOnSuccessDoesNotWaitForTheSlowMirror() {
        // The slow fork sleeps 10 s; the scope cancels it once the fast one answers.
        String winner = assertTimeoutPreemptively(Duration.ofSeconds(5), StructuredConcurrency::fastestMirror);
        assertEquals("fast mirror", winner);
    }
}
