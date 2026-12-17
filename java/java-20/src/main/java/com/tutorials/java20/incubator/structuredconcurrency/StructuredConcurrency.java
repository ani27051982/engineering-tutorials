package com.tutorials.java20.incubator.structuredconcurrency;

import java.io.PrintStream;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeoutException;
import jdk.incubator.concurrent.StructuredTaskScope;

/**
 * JEP 437 (INCUBATOR in Java 20, second incubator, module {@code jdk.incubator.concurrent}):
 * structured concurrency.
 *
 * <p>A {@link StructuredTaskScope} treats a group of concurrent subtasks as one unit of work:
 * they are forked inside the scope, the owner joins them, and the scope cannot be left while
 * any of them still runs. Failure handling and cancellation follow the block structure:
 * <ul>
 *   <li>{@link StructuredTaskScope.ShutdownOnFailure}: the first failing subtask shuts the
 *       scope down (the others are interrupted); {@code throwIfFailed()} rethrows it wrapped
 *       in an {@link ExecutionException}, or {@code throwIfFailed(Function)} maps it;</li>
 *   <li>{@link StructuredTaskScope.ShutdownOnSuccess}: the first successful result wins and
 *       the rest are cancelled; {@code result()} returns it;</li>
 *   <li>{@code joinUntil(Instant)}: join with a deadline, {@link TimeoutException} when it
 *       passes.</li>
 * </ul>
 * The API is unchanged from the first incubator (Java 19) except for one addition: subtasks
 * inherit the forking thread's <b>scoped value</b> bindings (JEP 429, see
 * {@code incubator.scopedvalues}). Incubator: needs {@code --add-modules
 * jdk.incubator.concurrent} plus {@code --enable-preview} (subtasks run in virtual threads).
 *
 * @author Animesh Kumar Dubey
 */
public final class StructuredConcurrency {

    /** Result of the "fan out to two services" example. */
    public record Quote(String product, int priceInCents) {
    }

    private StructuredConcurrency() {
    }

    /** Pretend catalogue call: product name after a short pause, failure for unknown ids. */
    static String fetchProduct(int id) throws InterruptedException {
        Thread.sleep(Duration.ofMillis(20));
        if (id <= 0) {
            throw new IllegalArgumentException("unknown product " + id);
        }
        return "product-" + id;
    }

    /** Pretend pricing call. */
    static int fetchPrice(int id) throws InterruptedException {
        Thread.sleep(Duration.ofMillis(30));
        return id * 100 + 99;
    }

    /** Both calls in parallel; either failure cancels the other and is rethrown. */
    public static Quote quote(int id) throws InterruptedException, ExecutionException {
        try (var scope = new StructuredTaskScope.ShutdownOnFailure()) {
            Future<String> product = scope.fork(() -> fetchProduct(id));
            Future<Integer> price = scope.fork(() -> fetchPrice(id));
            scope.join();          // wait for both, or for the first failure
            scope.throwIfFailed(); // ExecutionException(cause = the subtask's exception)
            return new Quote(product.resultNow(), price.resultNow());
        }
    }

    /**
     * Same, but the failure is mapped to a domain exception with
     * {@code throwIfFailed(Function)} instead of the generic ExecutionException.
     */
    public static Quote quoteOrExplain(int id) throws InterruptedException {
        try (var scope = new StructuredTaskScope.ShutdownOnFailure()) {
            Future<String> product = scope.fork(() -> fetchProduct(id));
            Future<Integer> price = scope.fork(() -> fetchPrice(id));
            scope.join();
            scope.throwIfFailed(cause -> new IllegalStateException("quote failed: " + cause.getMessage()));
            return new Quote(product.resultNow(), price.resultNow());
        }
    }

    /** The first replica to answer wins; the slow one is interrupted when the scope shuts down. */
    public static String firstReplica() throws InterruptedException, ExecutionException {
        try (var scope = new StructuredTaskScope.ShutdownOnSuccess<String>()) {
            scope.fork(() -> {
                Thread.sleep(Duration.ofSeconds(10));
                return "replica-slow";
            });
            scope.fork(() -> "replica-fast");
            scope.join();
            return scope.result();
        }
    }

    /**
     * joinUntil with a deadline that the slow subtask cannot meet. Returns the outcome; the
     * scope's close() then interrupts and waits for the subtask, so nothing leaks.
     */
    public static String withDeadline(Duration budget) throws InterruptedException {
        try (var scope = new StructuredTaskScope.ShutdownOnFailure()) {
            scope.fork(() -> {
                Thread.sleep(Duration.ofSeconds(10));
                return "too slow";
            });
            try {
                scope.joinUntil(Instant.now().plus(budget));
                return "finished in time?!";
            } catch (TimeoutException e) {
                return "TimeoutException after the deadline; close() cancels the subtask";
            }
        }
    }

    /** Prints the walkthrough. */
    public static void demo(PrintStream out) {
        out.println("[INCUBATOR in Java 20, JEP 437 (2nd incubator)] structured concurrency (jdk.incubator.concurrent)");
        try {
            out.println("quote(7) = " + quote(7));
            try {
                quote(0);
            } catch (ExecutionException e) {
                out.println("quote(0) -> ExecutionException caused by " + e.getCause().getClass().getSimpleName()
                        + ": " + e.getCause().getMessage());
            }
            try {
                quoteOrExplain(-1);
            } catch (IllegalStateException e) {
                out.println("quoteOrExplain(-1) -> IllegalStateException: " + e.getMessage());
            }
            out.println("firstReplica() = " + firstReplica());
            out.println("withDeadline(100 ms) -> " + withDeadline(Duration.ofMillis(100)));
        } catch (InterruptedException | ExecutionException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Runs the demo (needs --add-modules jdk.incubator.concurrent --enable-preview on JDK 20). */
    public static void main(String[] args) {
        demo(System.out);
    }
}
