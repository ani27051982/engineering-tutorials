package unit.preview;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java26.preview.structuredconcurrency.StructuredConcurrencyExample;
import com.tutorials.java26.preview.structuredconcurrency.StructuredConcurrencyExample.Dashboard;
import com.tutorials.java26.preview.structuredconcurrency.StructuredConcurrencyExample.PartialResults;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.StructuredTaskScope;
import java.util.concurrent.StructuredTaskScope.Subtask;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link StructuredConcurrencyExample} (JEP 525, PREVIEW in Java 26): every joiner
 * on its normal and failure path, plus cancellation of siblings.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class StructuredConcurrencyTest {

    @Test
    void bothSubtasksSucceed() throws Exception {
        assertEquals(new Dashboard("bob", 5), StructuredConcurrencyExample.dashboard(() -> "bob", () -> 5));
    }

    @Test
    void failureSurfacesAsFailedExceptionWithCause() {
        StructuredTaskScope.FailedException e = assertThrows(StructuredTaskScope.FailedException.class,
                () -> StructuredConcurrencyExample.dashboard(() -> {
                    throw new java.io.IOException("user db down");
                }, () -> 1));
        assertInstanceOf(java.io.IOException.class, e.getCause());
    }

    @Test
    void failureCancelsTheSlowSibling() throws Exception {
        AtomicBoolean finished = new AtomicBoolean();
        assertThrows(StructuredTaskScope.FailedException.class, () -> StructuredConcurrencyExample.dashboard(() -> {
            Thread.sleep(10_000); // interrupted by the cancellation
            finished.set(true);
            return "never";
        }, () -> {
            throw new IllegalStateException("fail fast");
        }));
        assertTrue(!finished.get(), "sibling should have been cancelled");
    }

    @Test
    void allSuccessfulKeepsForkOrder() throws Exception {
        List<Callable<Integer>> tasks = List.of(() -> {
            Thread.sleep(50);
            return 1;
        }, () -> 2, () -> 3);
        assertEquals(List.of(1, 2, 3), StructuredConcurrencyExample.all(tasks));
    }

    @Test
    void raceReturnsTheFirstSuccessEvenIfAnotherFails() throws Exception {
        List<Callable<String>> tasks = List.of(() -> {
            throw new IllegalStateException("replica 1 down");
        }, () -> "replica 2");
        assertEquals("replica 2", StructuredConcurrencyExample.race(tasks));
    }

    @Test
    void raceWithOnlyFailuresThrows() {
        List<Callable<String>> tasks = List.of(() -> {
            throw new IllegalStateException("a");
        }, () -> {
            throw new IllegalStateException("b");
        });
        assertThrows(StructuredTaskScope.FailedException.class, () -> StructuredConcurrencyExample.race(tasks));
    }

    @Test
    void timeoutIsReported() throws Exception {
        assertEquals("timed out", StructuredConcurrencyExample.withTimeout(() -> {
            Thread.sleep(10_000);
            return "late";
        }, Duration.ofMillis(50)));
    }

    @Test
    void fastTaskBeatsTheTimeout() throws Exception {
        assertEquals("quick", StructuredConcurrencyExample.withTimeout(() -> "quick", Duration.ofSeconds(10)));
    }

    @Test
    void customJoinerCollectsFailuresWithoutThrowing() throws Exception {
        List<Callable<Object>> tasks = List.of(() -> "ok", () -> {
            throw new IllegalStateException("z");
        }, () -> {
            throw new IllegalStateException("a");
        });
        assertEquals(List.of("a", "z"), StructuredConcurrencyExample.collectFailures(tasks));
    }

    @Test
    void subtasksInheritScopedValues() throws Exception {
        assertEquals("a:t1 b:t1", StructuredConcurrencyExample.inheritedTraceIds("t1"));
    }

    @Test
    void forkAfterCloseIsRejected() {
        var scope = StructuredTaskScope.open();
        scope.close();
        assertThrows(IllegalStateException.class, () -> scope.fork(() -> "x"));
    }

    @Test
    void onTimeoutOverrideReturnsWhatFinishedInTime() throws Exception {
        List<Callable<String>> tasks = List.of(() -> "b", () -> "a", () -> {
            Thread.sleep(10_000); // still running at the deadline: cancelled, not waited for
            return "slow";
        });
        long start = System.nanoTime();
        assertEquals(List.of("a", "b"), StructuredConcurrencyExample.partialWithin(tasks, Duration.ofMillis(500)));
        assertTrue(Duration.ofNanos(System.nanoTime() - start).toSeconds() < 5, "the slow subtask must be cancelled");
    }

    @Test
    void partialResultsWithoutTimeoutContainEverything() throws Exception {
        List<Callable<String>> tasks = List.of(() -> "x", () -> "y");
        assertEquals(List.of("x", "y"), StructuredConcurrencyExample.partialWithin(tasks, Duration.ofSeconds(30)));
    }

    /** After a timeout a subtask that is just finishing may still report while result() reads. */
    @Test
    void partialResultsCanBeReadWhileASubtaskStillReports() throws Exception {
        Subtask<String> finished;
        try (var scope = StructuredTaskScope.open(StructuredTaskScope.Joiner.<String>awaitAll())) {
            finished = scope.fork(() -> "late");
            scope.join();
        }
        PartialResults joiner = new PartialResults();
        Thread reporter = Thread.ofPlatform().start(() -> {
            for (int i = 0; i < 20_000; i++) {
                joiner.onComplete(finished);
            }
        });
        while (reporter.isAlive()) {
            joiner.result(); // threw ConcurrentModificationException when it read the live list
        }
        reporter.join();
        assertEquals(20_000, joiner.result().size());
    }

    @Test
    void allSuccessfulOrThrowReturnsResultsNotSubtasks() throws Exception {
        // Java 26: join() gives List<T>; in Java 25 it was Stream<Subtask<T>>.
        List<String> results = StructuredConcurrencyExample.all(List.of(() -> "only"));
        assertEquals("only", results.get(0));
    }
}
