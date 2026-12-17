package unit.preview;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java24.preview.structuredconcurrency.StructuredConcurrencyExample;
import com.tutorials.java24.preview.structuredconcurrency.StructuredConcurrencyExample.Dashboard;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.StructuredTaskScope;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link StructuredConcurrencyExample} (JEP 499, PREVIEW in Java 24, fourth
 * preview). They use the Java 24 shape of the API: {@code ShutdownOnFailure},
 * {@code ShutdownOnSuccess}, {@code joinUntil} and subclassing with {@code handleComplete}. Java 25
 * replaced all of this with {@code StructuredTaskScope.open(Joiner)}; see the java-25 folder.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class StructuredConcurrencyTest {

    @Test
    void bothSubtasksSucceed() throws Exception {
        assertEquals(new Dashboard("bob", 7), StructuredConcurrencyExample.dashboard(() -> "bob", () -> 7));
    }

    @Test
    void failureSurfacesAsExecutionExceptionWithTheOriginalCause() {
        ExecutionException e = assertThrows(ExecutionException.class,
                () -> StructuredConcurrencyExample.dashboard(() -> "bob", () -> {
                    throw new IllegalStateException("db down");
                }));
        assertInstanceOf(IllegalStateException.class, e.getCause());
        assertEquals("db down", e.getCause().getMessage());
    }

    @Test
    void failureCancelsTheSlowSibling() {
        // The slow sibling would sleep 10 s; ShutdownOnFailure interrupts it as soon as the other
        // subtask fails, so the whole call returns quickly.
        AtomicBoolean interrupted = new AtomicBoolean();
        long start = System.nanoTime();
        assertThrows(ExecutionException.class, () -> StructuredConcurrencyExample.dashboard(() -> {
            try {
                Thread.sleep(10_000);
            } catch (InterruptedException e) {
                interrupted.set(true);
                throw e;
            }
            return "late";
        }, () -> {
            throw new IllegalStateException("fail fast");
        }));
        assertTrue(Duration.ofNanos(System.nanoTime() - start).toMillis() < 5_000, "sibling was cancelled");
    }

    @Test
    void allKeepsForkOrderNotCompletionOrder() throws Exception {
        List<Callable<String>> tasks = List.of(() -> {
            Thread.sleep(100);
            return "first";
        }, () -> "second");
        assertEquals(List.of("first", "second"), StructuredConcurrencyExample.all(tasks));
    }

    @Test
    void raceReturnsTheFirstSuccessEvenIfAnotherFails() throws Exception {
        assertEquals("ok", StructuredConcurrencyExample.race(List.<Callable<String>>of(() -> {
            throw new IllegalStateException("replica 1 down");
        }, () -> "ok")));
    }

    @Test
    void raceWithOnlyFailuresThrowsExecutionException() {
        assertThrows(ExecutionException.class, () -> StructuredConcurrencyExample.race(List.<Callable<String>>of(() -> {
            throw new IllegalStateException("a");
        }, () -> {
            throw new IllegalStateException("b");
        })));
    }

    @Test
    void deadlineIsReportedAsTimedOut() throws Exception {
        assertEquals("timed out", StructuredConcurrencyExample.withDeadline(() -> {
            Thread.sleep(5_000);
            return "late";
        }, 50));
    }

    @Test
    void fastTaskBeatsTheDeadline() throws Exception {
        assertEquals("quick", StructuredConcurrencyExample.withDeadline(() -> "quick", 5_000));
    }

    @Test
    void customScopeCollectsFailuresWithoutThrowing() throws Exception {
        assertEquals(List.of("bad input", "bad state"), StructuredConcurrencyExample.collectFailures(List.of(
                () -> "fine",
                () -> {
                    throw new IllegalStateException("bad state");
                },
                () -> {
                    throw new IllegalArgumentException("bad input");
                })));
    }

    @Test
    void subtasksInheritScopedValues() throws Exception {
        assertEquals("a:t-1 b:t-1", StructuredConcurrencyExample.inheritedTraceIds("t-1"));
    }

    @Test
    void getBeforeJoinIsRejected() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        try (var scope = new StructuredTaskScope.ShutdownOnFailure()) {
            StructuredTaskScope.Subtask<String> task = scope.fork(() -> {
                release.await();
                return "x";
            });
            // The owner must join before reading results: get() on an unjoined subtask throws.
            assertThrows(IllegalStateException.class, task::get);
            release.countDown();
            scope.join().throwIfFailed();
            assertEquals("x", task.get());
        }
    }

    @Test
    void forkAfterShutdownDoesNotRunTheTask() throws Exception {
        AtomicBoolean ran = new AtomicBoolean();
        try (var scope = new StructuredTaskScope.ShutdownOnFailure()) {
            scope.shutdown();
            StructuredTaskScope.Subtask<Object> task = scope.fork(() -> {
                ran.set(true);
                return null;
            });
            scope.join();
            // A subtask forked after shutdown is never started; its state stays UNAVAILABLE.
            assertEquals(StructuredTaskScope.Subtask.State.UNAVAILABLE, task.state());
        }
        assertFalse(ran.get());
    }
}
