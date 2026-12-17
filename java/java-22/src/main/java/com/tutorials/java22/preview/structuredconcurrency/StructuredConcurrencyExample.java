package com.tutorials.java22.preview.structuredconcurrency;

import java.io.PrintStream;
import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.StructuredTaskScope;
import java.util.concurrent.StructuredTaskScope.Subtask;

/**
 * Structured concurrency (JEP 462, <strong>second PREVIEW in Java 22</strong>, unchanged from JEP 453 in Java 21): treat a group of
 * concurrent subtasks as one unit of work whose lifetime is bounded by a code block.
 *
 * <p>With a plain {@code ExecutorService}, if one of two parallel calls fails the other keeps
 * running ("thread leak"), cancellation has to be wired by hand, and a thread dump shows no relation
 * between the tasks. A {@link StructuredTaskScope} fixes that:
 * <ol>
 *   <li>open the scope in try-with-resources;</li>
 *   <li>{@code fork} subtasks (each runs in its own virtual thread);</li>
 *   <li>{@code join()} waits for them; a <em>policy</em> decides when to stop early:
 *     <ul>
 *       <li>{@link StructuredTaskScope.ShutdownOnFailure}: "all must succeed": the first failure
 *           cancels the others, {@code throwIfFailed()} rethrows it;</li>
 *       <li>{@link StructuredTaskScope.ShutdownOnSuccess}: "first answer wins": the first success
 *           cancels the rest, {@code result()} returns it.</li>
 *     </ul></li>
 *   <li>leaving the block guarantees no subtask is still running.</li>
 * </ol>
 * In Java 21 {@code fork} returns a {@link Subtask} (in Java 20 it returned a {@code Future}).
 * The API changed again in Java 25 ({@code StructuredTaskScope.open(Joiner)}), so this code is
 * tied to Java 21-23.
 *
 * @author Animesh Kumar Dubey
 */
public final class StructuredConcurrencyExample {

    /** Marker printed by the demo. */
    public static final String STATUS = "[PREVIEW in Java 22 (second preview), JEP 462]";

    private StructuredConcurrencyExample() {
    }

    /** The combined result of two parallel lookups. */
    public record Dashboard(String user, int orders) {
    }

    /**
     * Pretends to load a user name (blocks briefly, like a remote call).
     *
     * @param id user id; negative ids fail
     * @return the user name
     * @throws InterruptedException if cancelled
     */
    static String loadUser(int id) throws InterruptedException {
        Thread.sleep(Duration.ofMillis(20));
        if (id < 0) {
            throw new IllegalArgumentException("no user " + id);
        }
        return "user-" + id;
    }

    /**
     * Pretends to count the user's orders.
     *
     * @param id user id
     * @return the order count
     * @throws InterruptedException if cancelled
     */
    static int countOrders(int id) throws InterruptedException {
        Thread.sleep(Duration.ofMillis(30));
        return Math.abs(id) * 2;
    }

    /**
     * Loads user and orders in parallel; if either fails, the other is cancelled and the failure is
     * rethrown ("all must succeed").
     *
     * @param id user id
     * @return the dashboard
     * @throws InterruptedException if interrupted while joining
     * @throws ExecutionException wrapping the first subtask failure
     */
    public static Dashboard loadDashboard(int id) throws InterruptedException, ExecutionException {
        try (var scope = new StructuredTaskScope.ShutdownOnFailure()) {
            Subtask<String> user = scope.fork(() -> loadUser(id));
            Subtask<Integer> orders = scope.fork(() -> countOrders(id));
            scope.join()            // wait for both (or for the first failure)
                 .throwIfFailed();  // rethrow that failure wrapped in ExecutionException
            // Both succeeded, so get() is safe; calling it before join() would throw.
            return new Dashboard(user.get(), orders.get());
        }
    }

    /**
     * Asks several "replicas" and returns the first successful answer; the slower ones are
     * cancelled ("first answer wins").
     *
     * @param delaysMillis delay of each replica; the smallest wins
     * @return the fastest replica's answer
     * @throws InterruptedException if interrupted
     * @throws ExecutionException if every replica failed
     */
    public static String fastestReplica(int... delaysMillis) throws InterruptedException, ExecutionException {
        try (var scope = new StructuredTaskScope.ShutdownOnSuccess<String>()) {
            for (int delay : delaysMillis) {
                scope.fork(() -> {
                    Thread.sleep(Duration.ofMillis(delay));
                    return "replica answered after " + delay + " ms";
                });
            }
            scope.join();
            return scope.result(); // the first successful result
        }
    }

    /**
     * Reports the state of a subtask after a failing sibling shut the scope down.
     *
     * @return the states, e.g. "failing=FAILED slow=UNAVAILABLE"
     * @throws InterruptedException if interrupted
     */
    public static String statesAfterFailure() throws InterruptedException {
        try (var scope = new StructuredTaskScope.ShutdownOnFailure()) {
            Subtask<String> failing = scope.fork(() -> {
                throw new IllegalStateException("boom");
            });
            Subtask<String> slow = scope.fork(() -> {
                Thread.sleep(Duration.ofSeconds(10)); // interrupted by the shutdown
                return "never";
            });
            scope.join();
            // FAILED: threw; UNAVAILABLE: cancelled before completing.
            return "failing=" + failing.state() + " slow=" + slow.state()
                    + " exception=" + scope.exception().map(Throwable::getMessage).orElse("none");
        }
    }

    /**
     * Prints the walkthrough.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Structured concurrency " + STATUS + " ==");
        try {
            out.println("loadDashboard(7) = " + loadDashboard(7));
            try {
                loadDashboard(-1);
            } catch (ExecutionException e) {
                out.println("loadDashboard(-1) -> ExecutionException caused by "
                        + e.getCause().getClass().getSimpleName() + ": " + e.getCause().getMessage());
            }
            out.println("fastestReplica(300, 10, 200) = " + fastestReplica(300, 10, 200));
            out.println("states after failure: " + statesAfterFailure());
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
     * @param args unused
     */
    public static void main(String[] args) {
        demo(System.out);
    }
}
