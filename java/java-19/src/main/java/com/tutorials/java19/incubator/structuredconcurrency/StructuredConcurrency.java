package com.tutorials.java19.incubator.structuredconcurrency;

import java.io.PrintStream;
import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import jdk.incubator.concurrent.StructuredTaskScope;

/**
 * JEP 428 (INCUBATOR in Java 19, module {@code jdk.incubator.concurrent}): structured concurrency.
 *
 * <p>With an {@code ExecutorService}, subtasks that belong to one request live independently:
 * if one fails, the others keep running and leak; if the request is cancelled, nobody tells the
 * subtasks; thread dumps do not show which task started which. <b>Structured concurrency</b>
 * gives concurrent code the shape of a block: subtasks are forked inside a scope, and the
 * scope cannot be left before every subtask has finished.
 * <ul>
 *   <li>{@code fork(Callable)} starts a subtask in a new (virtual, by default) thread and
 *       returns a {@link Future};</li>
 *   <li>{@code join()} waits for all subtasks (or until the scope is shut down);</li>
 *   <li>{@link StructuredTaskScope.ShutdownOnFailure}: the first failure shuts the scope down
 *       and cancels the siblings; {@code throwIfFailed()} rethrows it;</li>
 *   <li>{@link StructuredTaskScope.ShutdownOnSuccess}: the first success wins and the siblings
 *       are cancelled; {@code result()} returns it;</li>
 *   <li>{@code close()} (try-with-resources) guarantees no subtask outlives the block.</li>
 * </ul>
 * In Java 19 this is an incubator API: compile and run with
 * {@code --add-modules jdk.incubator.concurrent}, plus {@code --enable-preview} because the
 * default thread factory makes virtual threads. The API changed a lot later and is still a
 * preview in Java 26 (Java 21 moved it to {@code java.util.concurrent}, {@code fork} now returns
 * a {@code Subtask}).
 *
 * @author Animesh Kumar Dubey
 */
public final class StructuredConcurrency {

    /** Result of the "fan out to two services" example. */
    public record Dashboard(String user, int openOrders) {
    }

    private StructuredConcurrency() {
    }

    /** Pretend remote call: returns a user name after a short pause, or fails. */
    static String fetchUser(int id) throws InterruptedException {
        Thread.sleep(Duration.ofMillis(20));
        if (id < 0) {
            throw new IllegalArgumentException("no user " + id);
        }
        return "user-" + id;
    }

    /** Pretend remote call: returns an order count after a short pause. */
    static int fetchOpenOrders(int id) throws InterruptedException {
        Thread.sleep(Duration.ofMillis(30));
        return id * 2;
    }

    /**
     * Runs both calls concurrently; if either fails the other is cancelled and the failure is
     * rethrown. Both futures are complete after {@code join()}, so {@code resultNow()} is safe.
     */
    public static Dashboard dashboard(int id) throws InterruptedException, ExecutionException {
        try (var scope = new StructuredTaskScope.ShutdownOnFailure()) {
            Future<String> user = scope.fork(() -> fetchUser(id));
            Future<Integer> orders = scope.fork(() -> fetchOpenOrders(id));
            scope.join();          // wait for both (or the first failure)
            scope.throwIfFailed(); // ExecutionException with the subtask's exception as cause
            return new Dashboard(user.resultNow(), orders.resultNow());
        }
    }

    /**
     * Asks two "mirrors" for the same data and returns whichever answers first; the slow one
     * is interrupted when the scope shuts down, so the call takes milliseconds, not seconds.
     */
    public static String fastestMirror() throws InterruptedException, ExecutionException {
        try (var scope = new StructuredTaskScope.ShutdownOnSuccess<String>()) {
            scope.fork(() -> {
                Thread.sleep(Duration.ofSeconds(10));
                return "slow mirror";
            });
            scope.fork(() -> "fast mirror");
            scope.join();
            return scope.result();
        }
    }

    /** Describes what happens when one subtask fails: the cause and that the sibling was cancelled. */
    public static String failingDashboard() throws InterruptedException {
        try {
            dashboard(-1);
            return "no failure?!";
        } catch (ExecutionException e) {
            return "ExecutionException caused by " + e.getCause().getClass().getSimpleName()
                    + ": " + e.getCause().getMessage();
        }
    }

    /** Prints the walkthrough. */
    public static void demo(PrintStream out) {
        out.println("[INCUBATOR in Java 19, JEP 428] structured concurrency (jdk.incubator.concurrent)");
        try {
            out.println("dashboard(21) = " + dashboard(21));
            out.println("dashboard(-1) -> " + failingDashboard());
            out.println("fastestMirror() = " + fastestMirror());
        } catch (InterruptedException | ExecutionException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Runs the demo on the console (needs --add-modules jdk.incubator.concurrent --enable-preview). */
    public static void main(String[] args) {
        demo(System.out);
    }
}
