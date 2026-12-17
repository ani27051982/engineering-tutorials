package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java19.futurestate.FutureStates;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link FutureStates}: Future.state/resultNow/exceptionNow in every state and
 * ExecutorService.close waiting for its tasks.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class FutureStatesTest {

    @Test
    void runningFutureReportsRunningAndRefusesResultNow() {
        CompletableFuture<String> f = new CompletableFuture<>();
        assertEquals(Future.State.RUNNING, f.state());
        assertThrows(IllegalStateException.class, f::resultNow);
        assertThrows(IllegalStateException.class, f::exceptionNow);
    }

    @Test
    void successfulFutureGivesResultWithoutCheckedExceptions() {
        CompletableFuture<String> f = CompletableFuture.completedFuture("ok");
        assertEquals(Future.State.SUCCESS, f.state());
        assertEquals("ok", f.resultNow());
        assertThrows(IllegalStateException.class, f::exceptionNow);
    }

    @Test
    void failedFutureGivesTheUnwrappedException() {
        CompletableFuture<String> f = CompletableFuture.failedFuture(new ArithmeticException("x"));
        assertEquals(Future.State.FAILED, f.state());
        assertInstanceOf(ArithmeticException.class, f.exceptionNow());
        assertThrows(IllegalStateException.class, f::resultNow);
    }

    @Test
    void cancelledFutureIsCancelledNotFailed() {
        CompletableFuture<String> f = new CompletableFuture<>();
        f.cancel(false);
        assertEquals(Future.State.CANCELLED, f.state());
        assertThrows(IllegalStateException.class, f::exceptionNow);
    }

    @Test
    void describeCoversAllStates() {
        assertEquals("RUNNING", FutureStates.describe(new CompletableFuture<>()));
        assertEquals("SUCCESS 1", FutureStates.describe(CompletableFuture.completedFuture(1)));
        assertEquals("FAILED IllegalStateException: no", FutureStates.describe(
                CompletableFuture.failedFuture(new IllegalStateException("no"))));
    }

    @Test
    void runAllWaitsForEveryTaskBeforeReturning() {
        List<String> results = FutureStates.runAll(List.of(() -> "a", () -> {
            Thread.sleep(50);
            return "b";
        }));
        assertEquals(List.of("SUCCESS a", "SUCCESS b"), results);
    }

    @Test
    void executorCloseWaitsForRunningTasks() {
        AtomicBoolean finished = new AtomicBoolean();
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try (pool) {
            pool.submit(() -> {
                Thread.sleep(100);
                finished.set(true);
                return null;
            });
        }
        assertTrue(finished.get());
        assertTrue(pool.isTerminated());
    }

    @Test
    void sumOfSuccessesIgnoresFailuresAndRunningFutures() {
        List<Future<Integer>> futures = List.of(CompletableFuture.completedFuture(5),
                CompletableFuture.failedFuture(new RuntimeException()), new CompletableFuture<>(),
                CompletableFuture.completedFuture(7));
        assertEquals(12, FutureStates.sumOfSuccesses(futures));
    }
}
