package com.tutorials.java19.futurestate;

import java.io.PrintStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;

/**
 * New in Java 19 (Standard, API): {@link Future#state()}, {@link Future#resultNow()},
 * {@link Future#exceptionNow()} and {@link ExecutorService#close()}.
 *
 * <p>Before Java 19, inspecting a finished future meant {@code isDone()} + {@code get()} with
 * its checked {@link ExecutionException} and {@link InterruptedException}, even when you
 * already knew the task had completed (for example after {@code invokeAll}). And shutting an
 * executor down correctly took three calls ({@code shutdown}, {@code awaitTermination} in a
 * loop, {@code shutdownNow} on interrupt) that people often got wrong.
 * <ul>
 *   <li>{@code state()} returns {@link Future.State} RUNNING, SUCCESS, FAILED or CANCELLED;</li>
 *   <li>{@code resultNow()} returns the result of a <em>successful</em> future, without checked
 *       exceptions; it throws {@link IllegalStateException} for any other state;</li>
 *   <li>{@code exceptionNow()} returns the exception of a <em>failed</em> future (unwrapped,
 *       no ExecutionException around it), else {@link IllegalStateException};</li>
 *   <li>{@code ExecutorService} is now {@link AutoCloseable}: {@code close()} = shutdown +
 *       wait for all tasks to finish, so try-with-resources gives structured clean-up.</li>
 * </ul>
 * {@link CompletableFuture}, {@link FutureTask} and {@code ForkJoinTask} implement them too.
 *
 * @author Animesh Kumar Dubey
 */
public final class FutureStates {

    private FutureStates() {
    }

    /** Describes a future by its state, using resultNow/exceptionNow (never blocks). */
    public static String describe(Future<?> future) {
        return switch (future.state()) {
            case RUNNING -> "RUNNING";
            case SUCCESS -> "SUCCESS " + future.resultNow();
            case FAILED -> "FAILED " + future.exceptionNow().getClass().getSimpleName() + ": "
                    + future.exceptionNow().getMessage();
            case CANCELLED -> "CANCELLED";
        };
    }

    /**
     * Runs the tasks on a pool inside try-with-resources. When the block ends, {@code close()}
     * has waited for every task, so all futures are done and can be read with resultNow().
     */
    public static List<String> runAll(List<java.util.concurrent.Callable<String>> tasks) {
        List<Future<String>> futures = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            for (var task : tasks) {
                futures.add(pool.submit(task));
            }
        } // close(): shutdown() + wait until every task has finished
        List<String> described = new ArrayList<>();
        for (Future<String> f : futures) {
            described.add(describe(f));
        }
        return described;
    }

    /** Sum of the successful results only, skipping failed tasks without try/catch. */
    public static int sumOfSuccesses(List<Future<Integer>> futures) {
        return futures.stream()
                .filter(f -> f.state() == Future.State.SUCCESS)
                .mapToInt(Future::resultNow)
                .sum();
    }

    /** Prints the walkthrough (every future is finished before it is described, so it is deterministic). */
    public static void demo(PrintStream out) {
        out.println("[STANDARD in Java 19, API] Future.state/resultNow/exceptionNow + ExecutorService.close");
        List<String> results = runAll(List.of(
                () -> "fast",
                () -> {
                    throw new IllegalStateException("task failed");
                },
                () -> "also fine"));
        results.forEach(r -> out.println("pool task -> " + r));

        CompletableFuture<String> pending = new CompletableFuture<>();
        out.println("new CompletableFuture -> " + describe(pending));
        try {
            pending.resultNow();
        } catch (IllegalStateException e) {
            out.println("resultNow() on a running future -> IllegalStateException");
        }
        pending.complete("done");
        out.println("after complete(\"done\") -> " + describe(pending));

        CompletableFuture<String> cancelled = new CompletableFuture<>();
        cancelled.cancel(true);
        out.println("after cancel(true) -> " + describe(cancelled));

        FutureTask<Integer> task = new FutureTask<>(() -> 6 * 7);
        task.run();
        out.println("FutureTask after run() -> " + describe(task));

        List<Future<Integer>> mixed = new ArrayList<>();
        try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
            mixed.add(pool.submit(() -> 10));
            mixed.add(pool.submit(() -> {
                throw new ArithmeticException("boom");
            }));
            mixed.add(pool.submit(() -> 32));
        }
        out.println("sum of successful results = " + sumOfSuccesses(mixed));
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
