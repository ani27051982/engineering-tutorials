package com.tutorials.java9.completablefuture;

import java.io.PrintStream;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * CompletableFuture additions (JEP 266 "More Concurrency Updates", Standard in Java 9).
 *
 * <ul>
 *   <li>{@code orTimeout(t, unit)}: fail the future with {@link TimeoutException} if it is not done
 *       in time. Java 8 had no non-blocking timeout at all.</li>
 *   <li>{@code completeOnTimeout(value, t, unit)}: use a fallback value instead of failing.</li>
 *   <li>{@code CompletableFuture.delayedExecutor(t, unit)}: an Executor that runs tasks after a delay
 *       (retries, back-off) without a ScheduledExecutorService.</li>
 *   <li>{@code failedFuture(ex)}, {@code completedStage(v)}, {@code failedStage(ex)}: factories.</li>
 *   <li>{@code copy()}: a defensive copy, so callers cannot complete your internal future.</li>
 *   <li>{@code minimalCompletionStage()}: a read-only view exposing only CompletionStage methods.</li>
 *   <li>{@code completeAsync(supplier)} and {@code newIncompleteFuture()} for subclassing.</li>
 * </ul>
 * Timeouts in this lesson are generous or use futures that never complete, so results do not
 * depend on machine speed.
 *
 * @author Animesh Kumar Dubey
 */
public final class CompletableFutureAdditionsExample {

    private CompletableFutureAdditionsExample() {
    }

    /**
     * orTimeout on a future that never completes.
     *
     * @return the type of the root cause after the timeout
     */
    public static String orTimeoutFails() {
        CompletableFuture<String> never = new CompletableFuture<>();
        try {
            never.orTimeout(50, TimeUnit.MILLISECONDS).join();
            return "completed?";
        } catch (CompletionException e) {
            return "CompletionException caused by " + e.getCause().getClass().getSimpleName();
        }
    }

    /**
     * completeOnTimeout supplies a fallback.
     *
     * @return the fallback value
     */
    public static String completeOnTimeoutFallback() {
        CompletableFuture<String> slow = new CompletableFuture<>();
        return slow.completeOnTimeout("cached-answer", 50, TimeUnit.MILLISECONDS).join();
    }

    /**
     * A future that is already done is not affected by a later timeout.
     *
     * @return the original value
     */
    public static String timeoutIgnoredWhenAlreadyDone() {
        return CompletableFuture.completedFuture("fast").orTimeout(1, TimeUnit.MILLISECONDS).join();
    }

    /**
     * delayedExecutor runs a task after at least the given delay.
     *
     * @param delayMillis the delay
     * @return true if at least that much time passed before the task ran
     */
    public static boolean delayedExecutorWaits(long delayMillis) {
        Executor later = CompletableFuture.delayedExecutor(delayMillis, TimeUnit.MILLISECONDS);
        long start = System.nanoTime();
        long ranAt = CompletableFuture.supplyAsync(System::nanoTime, later).join();
        return TimeUnit.NANOSECONDS.toMillis(ranAt - start) >= delayMillis;
    }

    /**
     * failedFuture creates an already-failed future in one call.
     *
     * @return the recovered value
     */
    public static String failedFutureRecovered() {
        return CompletableFuture.<String>failedFuture(new IllegalStateException("down"))
                .exceptionally(ex -> "recovered from " + ex.getMessage())
                .join();
    }

    /**
     * copy() protects the original: completing the copy does not complete the original.
     *
     * @return whether original and copy are done after completing only the copy
     */
    public static String copyIsDefensive() {
        CompletableFuture<String> internal = new CompletableFuture<>();
        CompletableFuture<String> handedOut = internal.copy();
        handedOut.complete("caller tampered");
        return "copy done=" + handedOut.isDone() + ", original done=" + internal.isDone();
    }

    /**
     * minimalCompletionStage hides the completion methods; casting back still gives an object whose
     * complete() throws UnsupportedOperationException.
     *
     * @return what happens when someone tries to complete the minimal stage
     */
    public static String minimalStageIsReadOnly() {
        CompletableFuture<String> internal = new CompletableFuture<>();
        CompletionStage<String> exposed = internal.minimalCompletionStage();
        try {
            ((CompletableFuture<String>) exposed).complete("hack");
            return "completed?";
        } catch (UnsupportedOperationException e) {
            internal.complete("real");
            return "complete() -> UnsupportedOperationException; value via toCompletableFuture: "
                    + exposed.toCompletableFuture().join();
        }
    }

    /**
     * completeAsync completes an existing future from a supplier on an executor.
     *
     * @return the completed value
     */
    public static String completeAsync() {
        return new CompletableFuture<String>().completeAsync(() -> "filled in later").join();
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("== CompletableFuture additions (JEP 266, Standard in Java 9) ==");
        out.println("orTimeout: " + orTimeoutFails());
        out.println("completeOnTimeout: " + completeOnTimeoutFallback());
        out.println("timeout on an already completed future: " + timeoutIgnoredWhenAlreadyDone());
        out.println("delayedExecutor(100 ms) waited at least 100 ms: " + delayedExecutorWaits(100));
        out.println("failedFuture: " + failedFutureRecovered());
        out.println("copy(): " + copyIsDefensive());
        out.println("minimalCompletionStage(): " + minimalStageIsReadOnly());
        out.println("completeAsync: " + completeAsync());
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
