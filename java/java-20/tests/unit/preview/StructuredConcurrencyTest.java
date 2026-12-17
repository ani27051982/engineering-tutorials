package unit.preview;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import com.tutorials.java20.incubator.structuredconcurrency.StructuredConcurrency;
import com.tutorials.java20.incubator.structuredconcurrency.StructuredConcurrency.Quote;
import java.time.Duration;
import java.util.concurrent.ExecutionException;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link StructuredConcurrency} (JEP 437, second incubator in Java 20).
 * Needs JDK 20 with the enable-preview and add-modules flags, so it only runs in CI.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class StructuredConcurrencyTest {

    @Test
    void bothSubtasksContribute() throws Exception {
        assertEquals(new Quote("product-7", 799), StructuredConcurrency.quote(7));
    }

    @Test
    void failureArrivesAsExecutionExceptionCause() {
        ExecutionException e = assertThrows(ExecutionException.class, () -> StructuredConcurrency.quote(0));
        assertInstanceOf(IllegalArgumentException.class, e.getCause());
        assertEquals("unknown product 0", e.getCause().getMessage());
    }

    @Test
    void failureCanBeMappedToADomainException() {
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> StructuredConcurrency.quoteOrExplain(-1));
        assertEquals("quote failed: unknown product -1", e.getMessage());
    }

    @Test
    void firstSuccessWinsAndTheSlowSubtaskIsCancelled() {
        String winner = assertTimeoutPreemptively(Duration.ofSeconds(5), StructuredConcurrency::firstReplica);
        assertEquals("replica-fast", winner);
    }

    @Test
    void deadlineIsEnforcedAndCloseDoesNotWaitTenSeconds() {
        String outcome = assertTimeoutPreemptively(Duration.ofSeconds(5),
                () -> StructuredConcurrency.withDeadline(Duration.ofMillis(100)));
        assertEquals("TimeoutException after the deadline; close() cancels the subtask", outcome);
    }
}
