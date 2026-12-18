package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java12.completablefuture.ExceptionallyExample;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link ExceptionallyExample}: success paths skip the recovery, failures are
 * recovered with a value or another stage, and the executor variants really use the executor.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ExceptionallyExampleTest {

    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> new Thread(r, "recovery-thread"));

    /** Shuts the test executor down. */
    @AfterEach
    void shutdown() {
        executor.shutdownNow();
    }

    /** exceptionallyAsync: success passes through, failure becomes the default value. */
    @Test
    void withDefault() {
        assertEquals("primary:1", ExceptionallyExample.withDefault(1, executor).join());
        assertEquals("default (unknown id -2)", ExceptionallyExample.withDefault(-2, executor).join());
    }

    /** The async recovery runs on the executor we pass. */
    @Test
    void recoveryRunsOnGivenExecutor() {
        AtomicReference<String> thread = new AtomicReference<>();
        CompletableFuture<String> failed = CompletableFuture.failedFuture(new IllegalStateException("x"));
        failed.exceptionallyAsync(t -> {
            thread.set(Thread.currentThread().getName());
            return "ok";
        }, executor).join();
        assertEquals("recovery-thread", thread.get());
    }

    /** exceptionallyCompose: the fallback is another async call. */
    @Test
    void withFallback() {
        assertEquals("primary:4", ExceptionallyExample.withFallback(4).join());
        assertEquals("fallback:4", ExceptionallyExample.withFallback(-4).join());
        assertEquals("fallback:4", ExceptionallyExample.withFallbackJava8(-4).toCompletableFuture().join());
    }

    /** A failing fallback fails the whole chain with the fallback's error. */
    @Test
    void failingFallback() {
        CompletionException e = assertThrows(CompletionException.class,
                () -> ExceptionallyExample.withFailingFallback(-1, executor).join());
        assertTrue(ExceptionallyExample.rootCause(e) instanceof IllegalStateException);
        assertEquals("primary:3", ExceptionallyExample.withFailingFallback(3, executor).join());
    }

    /** rootCause unwraps CompletionException only. */
    @Test
    void rootCause() {
        IllegalArgumentException cause = new IllegalArgumentException("c");
        assertSame(cause, ExceptionallyExample.rootCause(new CompletionException(cause)));
        assertSame(cause, ExceptionallyExample.rootCause(cause));
    }

    /** The Java 8 style passes a successful primary lookup straight through. */
    @Test
    void java8StyleKeepsAPrimaryResult() {
        assertEquals(ExceptionallyExample.withFallback(7).join(),
                ExceptionallyExample.withFallbackJava8(7).toCompletableFuture().join());
    }
}
