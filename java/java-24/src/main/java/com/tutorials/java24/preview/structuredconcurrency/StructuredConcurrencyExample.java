package com.tutorials.java24.preview.structuredconcurrency;

import java.io.PrintStream;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.StructuredTaskScope;
import java.util.concurrent.StructuredTaskScope.Subtask;
import java.util.concurrent.TimeoutException;

/**
 * Structured concurrency (JEP 499, PREVIEW in Java 24, fourth preview, API unchanged since
 * Java 21): a group of concurrent subtasks is one unit of work with a clear owner, lifetime and
 * error handling.
 *
 * <p>The problem it solves: with an {@code ExecutorService}, if one of two parallel calls fails
 * the other keeps running (a thread leak), cancellation must be wired by hand, and thread dumps do
 * not show which task spawned which. In a {@link StructuredTaskScope} subtasks cannot outlive the
 * {@code try} block, a failure can shut down the siblings, and the owner's interrupt propagates.
 *
 * <p>Java 24 API (replaced in Java 25 by {@code StructuredTaskScope.open(Joiner)}):
 * <ul>
 *   <li>{@code new StructuredTaskScope.ShutdownOnFailure()}: all must succeed; after
 *       {@code join()}, {@code throwIfFailed()} rethrows the first failure wrapped in an
 *       {@link ExecutionException};</li>
 *   <li>{@code new StructuredTaskScope.ShutdownOnSuccess<T>()}: first success wins,
 *       {@code result()} returns it;</li>
 *   <li>{@code joinUntil(Instant)}: like join with a deadline ({@link TimeoutException});</li>
 *   <li>subclassing {@link StructuredTaskScope} and overriding {@code handleComplete} gives a
 *       custom policy.</li>
 * </ul>
 * Subtasks run in virtual threads and inherit the owner's scoped-value bindings.
 * [PREVIEW in Java 24, JEP 499]
 *
 * @author Animesh Kumar Dubey
 */
public final class StructuredConcurrencyExample {

    /** Request context inherited by forked subtasks. */
    public static final ScopedValue<String> TRACE_ID = ScopedValue.newInstance();

    private StructuredConcurrencyExample() {
    }

    /** Result of two parallel lookups. */
    public record Dashboard(String user, int orders) {
    }

    /**
     * Fetches a user and an order count in parallel; both must succeed.
     *
     * @param user callable producing the user
     * @param orders callable producing the order count
     * @return the combined dashboard
     * @throws InterruptedException if interrupted while joining
     * @throws ExecutionException if a subtask failed (cause = its exception)
     */
    public static Dashboard dashboard(Callable<String> user, Callable<Integer> orders) throws InterruptedException, ExecutionException {
        try (var scope = new StructuredTaskScope.ShutdownOnFailure()) {
            Subtask<String> userTask = scope.fork(user);
            Subtask<Integer> ordersTask = scope.fork(orders);
            scope.join()            // wait for both (or for the first failure, which shuts down the other)
                    .throwIfFailed(); // rethrow that failure as ExecutionException
            return new Dashboard(userTask.get(), ordersTask.get());
        }
    }

    /**
     * Runs all tasks and returns their results in fork order (ShutdownOnFailure has no
     * "collect all" helper, so keep the Subtask handles).
     *
     * @param tasks tasks to run concurrently
     * @param <T> result type
     * @return results in the given order
     * @throws InterruptedException if interrupted
     * @throws ExecutionException if any task failed
     */
    public static <T> List<T> all(List<Callable<T>> tasks) throws InterruptedException, ExecutionException {
        try (var scope = new StructuredTaskScope.ShutdownOnFailure()) {
            List<Subtask<T>> subtasks = tasks.stream().map(scope::fork).toList();
            scope.join().throwIfFailed();
            return subtasks.stream().map(Subtask::get).toList();
        }
    }

    /**
     * Races the tasks: the first successful result wins and the others are cancelled.
     *
     * @param tasks competing tasks
     * @param <T> result type
     * @return the first successful result
     * @throws InterruptedException if interrupted
     * @throws ExecutionException if every task failed
     */
    public static <T> T race(List<Callable<T>> tasks) throws InterruptedException, ExecutionException {
        try (var scope = new StructuredTaskScope.ShutdownOnSuccess<T>()) {
            tasks.forEach(scope::fork);
            scope.join();
            return scope.result();
        }
    }

    /**
     * Waits for a task until a deadline.
     *
     * @param task the task
     * @param timeoutMillis how long to wait
     * @return the result, or "timed out"
     * @throws InterruptedException if interrupted
     * @throws ExecutionException if the task failed
     */
    public static String withDeadline(Callable<String> task, long timeoutMillis) throws InterruptedException, ExecutionException {
        try (var scope = new StructuredTaskScope.ShutdownOnSuccess<String>()) {
            scope.fork(task);
            try {
                scope.joinUntil(Instant.now().plusMillis(timeoutMillis));
            } catch (TimeoutException e) {
                return "timed out"; // close() at the end of try cancels the still-running subtask
            }
            return scope.result();
        }
    }

    /** A custom policy by subclassing: collect failure messages, never shut down. */
    public static final class FailureCollector extends StructuredTaskScope<Object> {
        private final List<String> failures = Collections.synchronizedList(new ArrayList<>());

        @Override
        protected void handleComplete(Subtask<?> subtask) {
            if (subtask.state() == Subtask.State.FAILED) {
                failures.add(subtask.exception().getMessage());
            }
        }

        /**
         * The collected messages, sorted (completion order is not deterministic).
         *
         * @return failure messages
         */
        public List<String> failures() {
            return failures.stream().sorted().toList();
        }
    }

    /**
     * Runs tasks with {@link FailureCollector}.
     *
     * @param tasks tasks, some of which may throw
     * @return sorted failure messages
     * @throws InterruptedException if interrupted
     */
    public static List<String> collectFailures(List<Callable<Object>> tasks) throws InterruptedException {
        try (var scope = new FailureCollector()) {
            tasks.forEach(scope::fork);
            scope.join();
            return scope.failures();
        }
    }

    /**
     * Scoped-value inheritance: forked subtasks see the owner's binding.
     *
     * @param traceId value to bind
     * @return what two subtasks saw
     * @throws Exception if a subtask fails
     */
    public static String inheritedTraceIds(String traceId) throws Exception {
        return ScopedValue.where(TRACE_ID, traceId).call(() -> {
            try (var scope = new StructuredTaskScope.ShutdownOnFailure()) {
                Subtask<String> a = scope.fork(() -> "a:" + TRACE_ID.get());
                Subtask<String> b = scope.fork(() -> "b:" + TRACE_ID.get());
                scope.join().throwIfFailed();
                return a.get() + " " + b.get();
            }
        });
    }

    /**
     * Prints the walkthrough. [PREVIEW in Java 24, JEP 499]
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Structured concurrency [PREVIEW in Java 24, JEP 499] ==");
        try {
            out.println("dashboard = " + dashboard(() -> "alice", () -> 3));
            try {
                dashboard(() -> "alice", () -> {
                    throw new IllegalStateException("orders service down");
                });
            } catch (ExecutionException e) {
                out.println("ShutdownOnFailure.throwIfFailed -> ExecutionException, cause: " + e.getCause().getMessage());
            }
            out.println("all -> " + all(List.of(() -> 1, () -> 2, () -> 3)));
            out.println("ShutdownOnSuccess race -> " + race(List.of(
                    () -> {
                        Thread.sleep(2_000);
                        return "slow replica";
                    },
                    () -> "fast replica")));
            out.println("joinUntil(now + 50 ms) on a 5 s task -> " + withDeadline(() -> {
                Thread.sleep(5_000);
                return "late";
            }, 50));
            out.println("custom scope collected failures: " + collectFailures(List.of(
                    () -> "ok",
                    () -> {
                        throw new IllegalArgumentException("bad input");
                    },
                    () -> {
                        throw new IllegalStateException("bad state");
                    })));
            out.println("scoped value inherited by subtasks: " + inheritedTraceIds("trace-42"));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Runs the demo on the console (needs --enable-preview on JDK 24).
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        demo(System.out);
    }
}
