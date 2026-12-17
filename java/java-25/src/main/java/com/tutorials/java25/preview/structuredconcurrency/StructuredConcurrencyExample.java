package com.tutorials.java25.preview.structuredconcurrency;

import java.io.PrintStream;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.StructuredTaskScope;
import java.util.concurrent.StructuredTaskScope.Joiner;
import java.util.concurrent.StructuredTaskScope.Subtask;

/**
 * Structured concurrency (JEP 505, PREVIEW in Java 25, fifth preview): a group of concurrent
 * subtasks is treated as one unit of work with a clear owner, lifetime and error handling.
 *
 * <p>The problem it solves: with an {@code ExecutorService}, if one of two parallel calls fails
 * the other keeps running (a thread leak), cancellation must be wired by hand, and thread dumps
 * do not show which task spawned which. In a {@link StructuredTaskScope} the subtasks cannot
 * outlive the {@code try} block, a failure cancels the siblings, and an interrupt of the owner
 * propagates to them.
 *
 * <p>Java 25 redesigned the API (vs. the 21-24 previews): there are no public constructors or
 * subclasses such as {@code ShutdownOnFailure}; a scope is created with {@code open()} and a
 * {@link Joiner} decides what {@code join()} returns and when to cancel:
 * <ul>
 *   <li>{@code open()}: all must succeed, the first failure cancels the rest and {@code join()}
 *       throws {@link StructuredTaskScope.FailedException};</li>
 *   <li>{@code Joiner.allSuccessfulOrThrow()}: {@code join()} returns a stream of the subtasks;</li>
 *   <li>{@code Joiner.anySuccessfulResultOrThrow()}: the first success wins, the rest are cancelled;</li>
 *   <li>{@code Joiner.awaitAll()}: wait for everything, failures included;</li>
 *   <li>a configuration function sets a timeout ({@code withTimeout}), a name or a thread factory.</li>
 * </ul>
 * Subtasks run in virtual threads by default and inherit the owner's {@link ScopedValue} bindings.
 * [PREVIEW in Java 25, JEP 505]
 *
 * @author Animesh Kumar Dubey
 */
public final class StructuredConcurrencyExample {

    /** Request context inherited by the forked subtasks. */
    public static final ScopedValue<String> TRACE_ID = ScopedValue.newInstance();

    private StructuredConcurrencyExample() {
    }

    /** Result of combining two parallel lookups. */
    public record Dashboard(String user, int orders) {
    }

    /**
     * Fetches a user and an order count in parallel; both must succeed (default joiner).
     *
     * @param user callable producing the user
     * @param orders callable producing the order count
     * @return the combined dashboard
     * @throws InterruptedException if interrupted while joining
     * @throws StructuredTaskScope.FailedException if a subtask fails (cause = its exception)
     */
    public static Dashboard dashboard(Callable<String> user, Callable<Integer> orders) throws InterruptedException {
        try (var scope = StructuredTaskScope.open()) {
            Subtask<String> userTask = scope.fork(user);
            Subtask<Integer> ordersTask = scope.fork(orders);
            scope.join(); // waits for both, or throws on the first failure
            return new Dashboard(userTask.get(), ordersTask.get());
        }
    }

    /**
     * Runs all tasks and collects their results in fork order.
     *
     * @param tasks tasks to run concurrently
     * @param <T> result type
     * @return results, in the order the tasks were given
     * @throws InterruptedException if interrupted while joining
     */
    public static <T> List<T> all(List<Callable<T>> tasks) throws InterruptedException {
        try (var scope = StructuredTaskScope.open(Joiner.<T>allSuccessfulOrThrow())) {
            tasks.forEach(scope::fork);
            // Java 25: join() returns Stream<Subtask<T>> (Java 26 changes this to List<T>).
            return scope.join().map(Subtask::get).toList();
        }
    }

    /**
     * Races the tasks: the first successful result is returned and the others are cancelled.
     *
     * @param tasks competing tasks (e.g. the same query against two replicas)
     * @param <T> result type
     * @return the first successful result
     * @throws InterruptedException if interrupted while joining
     */
    public static <T> T race(List<Callable<T>> tasks) throws InterruptedException {
        try (var scope = StructuredTaskScope.open(Joiner.<T>anySuccessfulResultOrThrow())) {
            tasks.forEach(scope::fork);
            return scope.join();
        }
    }

    /**
     * Runs a task under a timeout set through the configuration function.
     *
     * @param task the task
     * @param timeout how long to wait
     * @return the result, or "timed out" if join() threw TimeoutException
     * @throws InterruptedException if interrupted while joining
     */
    public static String withTimeout(Callable<String> task, Duration timeout) throws InterruptedException {
        try (var scope = StructuredTaskScope.open(Joiner.<String>anySuccessfulResultOrThrow(), cf -> cf.withTimeout(timeout))) {
            scope.fork(task);
            return scope.join();
        } catch (StructuredTaskScope.TimeoutException e) {
            return "timed out";
        }
    }

    /**
     * A custom joiner that collects the failures' messages instead of throwing, showing the
     * {@link Joiner} callback interface. Only {@code result()} is abstract.
     */
    public static final class FailureCollector implements Joiner<Object, List<String>> {
        // onComplete may be called from several subtask threads at once.
        private final List<String> failures = Collections.synchronizedList(new ArrayList<>());

        @Override
        public boolean onComplete(Subtask<?> subtask) {
            if (subtask.state() == Subtask.State.FAILED) {
                failures.add(subtask.exception().getMessage());
            }
            return false; // false = do not cancel the scope
        }

        @Override
        public List<String> result() {
            return failures.stream().sorted().toList(); // sorted: completion order is not deterministic
        }
    }

    /**
     * Runs tasks with {@link FailureCollector}.
     *
     * @param tasks tasks, some of which may throw
     * @return sorted failure messages
     * @throws InterruptedException if interrupted while joining
     */
    public static List<String> collectFailures(List<Callable<Object>> tasks) throws InterruptedException {
        try (var scope = StructuredTaskScope.open(new FailureCollector())) {
            tasks.forEach(scope::fork);
            return scope.join();
        }
    }

    /**
     * Shows scoped value inheritance: forked subtasks see the owner's binding.
     *
     * @param traceId value to bind
     * @return what two subtasks saw, joined
     * @throws InterruptedException if interrupted
     */
    public static String inheritedTraceIds(String traceId) throws InterruptedException {
        return ScopedValue.where(TRACE_ID, traceId).call(() -> {
            try (var scope = StructuredTaskScope.open()) {
                Subtask<String> a = scope.fork(() -> "a:" + TRACE_ID.get());
                Subtask<String> b = scope.fork(() -> "b:" + TRACE_ID.get());
                scope.join();
                return a.get() + " " + b.get();
            }
        });
    }

    /**
     * Prints the walkthrough (sleeps make the outcome of the race deterministic).
     * [PREVIEW in Java 25, JEP 505]
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Structured concurrency [PREVIEW in Java 25, JEP 505] ==");
        try {
            out.println("dashboard = " + dashboard(() -> "alice", () -> 3));
            try {
                dashboard(() -> "alice", () -> {
                    throw new IllegalStateException("orders service down");
                });
            } catch (StructuredTaskScope.FailedException e) {
                out.println("one subtask failed -> FailedException, cause: " + e.getCause().getMessage());
            }
            out.println("allSuccessfulOrThrow -> " + all(List.of(() -> 1, () -> 2, () -> 3)));
            out.println("anySuccessfulResultOrThrow -> " + race(List.of(
                    () -> {
                        Thread.sleep(2_000);
                        return "slow replica";
                    },
                    () -> "fast replica")));
            out.println("withTimeout(50 ms) on a 5 s task -> " + withTimeout(() -> {
                Thread.sleep(5_000);
                return "late";
            }, Duration.ofMillis(50)));
            out.println("custom joiner collected failures: " + collectFailures(List.of(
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
        }
    }

    /**
     * Runs the demo on the console (needs --enable-preview).
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        demo(System.out);
    }
}
