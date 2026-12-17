package com.tutorials.java25.forkjoin;

import java.io.PrintStream;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.ForkJoinTask;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * {@link ForkJoinPool} implements {@link ScheduledExecutorService} since Java 25 (API change, no
 * JEP), and gains {@link ForkJoinPool#submitWithTimeout}.
 *
 * <p>The problem: delayed or periodic work needed a separate {@code ScheduledThreadPoolExecutor}
 * with its own threads, even in applications that already use the common pool. Now the common
 * pool (or any ForkJoinPool) can schedule. {@code submitWithTimeout} runs a task and, if it is not
 * done in time, cancels it (or runs a custom timeout action), replacing hand-made
 * "schedule a canceller" code.
 *
 * <p>Note: when you use the common pool, delayed tasks are cancelled at shutdown only if you
 * call {@link ForkJoinPool#cancelDelayedTasksOnShutdown()}; the examples use their own pools and
 * close them.
 *
 * @author Animesh Kumar Dubey
 */
public final class ForkJoinSchedulingExample {

    private ForkJoinSchedulingExample() {
    }

    /**
     * Schedules a value-returning task with a delay on a ForkJoinPool, used through the
     * {@link ScheduledExecutorService} interface.
     *
     * @param value what the task returns
     * @param delayMillis delay before it runs
     * @return the task's result
     * @throws InterruptedException if interrupted while waiting
     * @throws ExecutionException if the task failed
     */
    public static String scheduleLater(String value, long delayMillis) throws InterruptedException, ExecutionException {
        try (ForkJoinPool pool = new ForkJoinPool(2)) {
            ScheduledExecutorService scheduler = pool; // compiles only since Java 25
            ScheduledFuture<String> future = scheduler.schedule(() -> value, delayMillis, TimeUnit.MILLISECONDS);
            return future.get();
        }
    }

    /**
     * Runs a task with a timeout. The default timeout action (null) cancels the task.
     *
     * @param workMillis how long the task works
     * @param timeoutMillis how long we are willing to wait
     * @return "done" or "cancelled"
     * @throws InterruptedException if interrupted while waiting
     */
    public static String runWithTimeout(long workMillis, long timeoutMillis) throws InterruptedException {
        try (ForkJoinPool pool = new ForkJoinPool(2)) {
            ForkJoinTask<String> task = pool.submitWithTimeout(() -> {
                Thread.sleep(workMillis);
                return "done";
            }, timeoutMillis, TimeUnit.MILLISECONDS, null);
            try {
                return task.get();
            } catch (CancellationException e) {
                return "cancelled";
            } catch (ExecutionException e) {
                return "failed: " + e.getCause();
            }
        }
    }

    /**
     * Runs a task with a timeout action that completes the task with a fallback value instead of
     * cancelling it.
     *
     * @param workMillis how long the task works
     * @param timeoutMillis the timeout
     * @return the task's value or the fallback
     * @throws InterruptedException if interrupted
     * @throws ExecutionException if the task failed
     */
    public static String runWithFallback(long workMillis, long timeoutMillis) throws InterruptedException, ExecutionException {
        ForkJoinPool pool = new ForkJoinPool(2);
        try {
            ForkJoinTask<String> task = pool.submitWithTimeout(() -> {
                Thread.sleep(workMillis);
                return "fresh value";
            }, timeoutMillis, TimeUnit.MILLISECONDS, t -> t.complete("cached value"));
            return task.get();
        } finally {
            // Completing a task does NOT stop the code that is still running inside it: the
            // worker would keep sleeping, and close() would wait for it. shutdownNow()
            // interrupts the leftover work so the pool ends promptly. In real code make the
            // task itself responsive to interruption or cancellation.
            pool.shutdownNow();
            pool.awaitTermination(5, TimeUnit.SECONDS);
        }
    }

    /**
     * Prints the walkthrough (delays are chosen far apart, so the outcome is stable).
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== ForkJoinPool as ScheduledExecutorService, submitWithTimeout (Java 25) ==");
        try {
            out.println("schedule(() -> \"tick\", 50 ms) -> " + scheduleLater("tick", 50));
            out.println("submitWithTimeout(work 10 ms, timeout 5 s)   -> " + runWithTimeout(10, 5_000));
            out.println("submitWithTimeout(work 5 s, timeout 50 ms)   -> " + runWithTimeout(5_000, 50));
            out.println("timeout action t.complete(\"cached value\")    -> " + runWithFallback(5_000, 50));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        } catch (ExecutionException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Runs the demo on the console.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        demo(System.out);
    }
}
