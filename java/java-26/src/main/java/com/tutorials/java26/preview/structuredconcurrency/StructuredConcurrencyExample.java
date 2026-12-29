package com.tutorials.java26.preview.structuredconcurrency;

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
 * Structured concurrency (JEP 525, PREVIEW in Java 26, sixth preview): a group of concurrent
 * subtasks is treated as one unit of work with a clear owner, lifetime and error handling.
 *
 * <p>The problem it solves: with an {@code ExecutorService}, if one of two parallel calls fails
 * the other keeps running (a thread leak), cancellation must be wired by hand, and thread dumps
 * do not show which task spawned which. In a {@link StructuredTaskScope} the subtasks cannot
 * outlive the {@code try} block, a failure cancels the siblings, and an interrupt of the owner
 * propagates to them.
 *
 * <p>The shape of the API is the one from Java 25 ({@code open()} plus a {@link Joiner}); Java 26
 * polishes it:
 * <ul>
 *   <li>{@code Joiner.allSuccessfulOrThrow()} now makes {@code join()} return the
 *       <em>results</em> as a {@code List<T>} in fork order (Java 25: a stream of subtasks);</li>
 *   <li>{@code anySuccessfulResultOrThrow()} was renamed {@code anySuccessfulOrThrow()};</li>
 *   <li>a joiner can override the new {@code onTimeout()}: by default a timeout makes
 *       {@code join()} throw {@link StructuredTaskScope.TimeoutException}, but a joiner may
 *       instead return what it has collected so far;</li>
 *   <li>the configuration parameter of {@code open(joiner, config)} is a
 *       {@code UnaryOperator<Configuration>} (a lambda like {@code cf -> cf.withTimeout(d)}
 *       compiles unchanged);</li>
 *   <li>{@code Joiner.onComplete} takes {@code Subtask<T>}, so a custom joiner overrides it with
 *       its own type argument.</li>
 * </ul>
 * Subtasks run in virtual threads by default and inherit the owner's {@link ScopedValue} bindings.
 * [PREVIEW in Java 26, JEP 525]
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
            return scope.join(); // Java 26: the results themselves, as a List<T>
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
        try (var scope = StructuredTaskScope.open(Joiner.<T>anySuccessfulOrThrow())) {
            tasks.forEach(scope::fork);
            return scope.join();
        }
    }

    /**
     * Runs a task under a timeout set through the configuration operator. The built-in joiners
     * keep the default {@code onTimeout()}, so {@code join()} throws.
     *
     * @param task the task
     * @param timeout how long to wait
     * @return the result, or "timed out" if join() threw TimeoutException
     * @throws InterruptedException if interrupted while joining
     */
    public static String withTimeout(Callable<String> task, Duration timeout) throws InterruptedException {
        try (var scope = StructuredTaskScope.open(Joiner.<String>anySuccessfulOrThrow(), cf -> cf.withTimeout(timeout))) {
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

        /**
         * Called once per finished subtask.
         *
         * @param subtask the finished subtask
         * @return false, so the scope is never cancelled early
         */
        @Override
        public boolean onComplete(Subtask<Object> subtask) {
            if (subtask.state() == Subtask.State.FAILED) {
                failures.add(subtask.exception().getMessage());
            }
            return false; // false = do not cancel the scope
        }

        /**
         * What {@code join()} returns.
         *
         * @return the failure messages, sorted (completion order is not deterministic)
         */
        @Override
        public List<String> result() {
            return failures.stream().sorted().toList();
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
     * A joiner that returns whatever succeeded before the deadline (new in Java 26: override
     * {@code onTimeout()} so that a timeout is not an error). Typical use: a search page that
     * shows the results of the fast backends and skips the slow one.
     */
    public static final class PartialResults implements Joiner<String, List<String>> {
        private final List<String> results = Collections.synchronizedList(new ArrayList<>());

        /**
         * Keeps the result of every successful subtask.
         *
         * @param subtask the finished subtask
         * @return false, so the scope is not cancelled
         */
        @Override
        public boolean onComplete(Subtask<String> subtask) {
            if (subtask.state() == Subtask.State.SUCCESS) {
                results.add(subtask.get());
            }
            return false;
        }

        /** Called when the timeout expires: do not throw, so {@code join()} calls result(). */
        @Override
        public void onTimeout() {
            // Intentionally empty. The scope is cancelled (slow subtasks are interrupted) and
            // join() returns result() instead of throwing TimeoutException.
        }

        /**
         * What {@code join()} returns.
         *
         * @return successful results so far, sorted
         */
        @Override
        public List<String> result() {
            // After a timeout a subtask that is just finishing can still call onComplete. The
            // synchronized list protects single calls, not iteration, so sort a copy of it.
            return List.copyOf(results).stream().sorted().toList();
        }
    }

    /**
     * Runs tasks with a deadline and returns what finished in time.
     *
     * @param tasks backends to query
     * @param timeout the deadline
     * @return sorted results of the subtasks that succeeded before the deadline
     * @throws InterruptedException if interrupted while joining
     */
    public static List<String> partialWithin(List<Callable<String>> tasks, Duration timeout) throws InterruptedException {
        try (var scope = StructuredTaskScope.open(new PartialResults(), cf -> cf.withTimeout(timeout))) {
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
     * Prints the walkthrough (sleeps make the outcomes deterministic).
     * [PREVIEW in Java 26, JEP 525]
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Structured concurrency [PREVIEW in Java 26, JEP 525] ==");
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
            out.println("anySuccessfulOrThrow -> " + race(List.of(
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
            out.println("onTimeout() returning partial results within 1 s: " + partialWithin(List.of(
                    () -> "fast backend",
                    () -> "cache",
                    () -> {
                        Thread.sleep(10_000);
                        return "slow backend";
                    }), Duration.ofSeconds(1)));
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
