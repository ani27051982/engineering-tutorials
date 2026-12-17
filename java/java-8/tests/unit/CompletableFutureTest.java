package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java8.completablefuture.CompletableFutureExample;
import java.util.Arrays;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link CompletableFutureExample}: combine, compose, recovery and exception
 * wrapping. Each test uses its own small executor, shut down afterwards.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class CompletableFutureTest {

    private ExecutorService pool;

    @BeforeEach
    void startPool() {
        pool = Executors.newFixedThreadPool(2);
    }

    @AfterEach
    void stopPool() {
        pool.shutdownNow();
    }

    @Test
    void thenCombineJoinsTwoIndependentResults() {
        assertEquals(1428, (int) CompletableFutureExample.grossPrice("book", "DE", pool).join()); // 1200 + 19%
        assertEquals(165, (int) CompletableFutureExample.grossPrice("pen", "FR", pool).join());   // 150 + 10%
    }

    @Test
    void thenComposeChainsAsyncSteps() {
        assertEquals("book=1200", CompletableFutureExample.lookupThenPrice("p-book", pool).join());
    }

    @Test
    void failurePropagatesThroughJoinAsCompletionException() {
        CompletionException e = assertThrows(CompletionException.class,
                () -> CompletableFutureExample.grossPrice("lamp", "DE", pool).join());
        assertTrue(e.getCause() instanceof IllegalArgumentException);
    }

    @Test
    void exceptionallyAndHandleRecover() {
        assertEquals(-1, (int) CompletableFutureExample.priceOrFallback("lamp", pool).join());
        assertEquals(150, (int) CompletableFutureExample.priceOrFallback("pen", pool).join());
        assertEquals("failed:unknown product lamp", CompletableFutureExample.describeOutcome("lamp", pool).join());
    }

    @Test
    void allOfKeepsInputOrder() {
        assertEquals(Arrays.asList(150, 1200, 150), CompletableFutureExample.priceAll(Arrays.asList("pen", "book", "pen"), pool));
    }

    @Test
    void joinAndGetWrapDifferently() {
        assertEquals("join -> CompletionException(cause=IllegalStateException), "
                + "get -> ExecutionException(cause=IllegalStateException)", CompletableFutureExample.joinVersusGet());
        assertEquals("dependent stage saw [delivered], isDone=true", CompletableFutureExample.manualCompletion());
    }
}
