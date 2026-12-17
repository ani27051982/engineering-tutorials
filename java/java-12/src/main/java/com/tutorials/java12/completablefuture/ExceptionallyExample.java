package com.tutorials.java12.completablefuture;

import java.io.PrintStream;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * New recovery methods on {@code CompletionStage}/{@code CompletableFuture} in Java 12:
 * {@code exceptionallyAsync}, {@code exceptionallyCompose} and {@code exceptionallyComposeAsync}.
 *
 * <p>Java 8's {@code exceptionally(fn)} recovers from a failure with a plain value, computed on
 * whichever thread completed the future. Java 12 fills the gaps:
 * <ul>
 *   <li>{@code exceptionallyAsync(fn[, executor])}: same as {@code exceptionally}, but the
 *       recovery runs on an executor (useful when it is slow or must not run on an I/O thread).</li>
 *   <li>{@code exceptionallyCompose(fn)}: the recovery returns another {@code CompletionStage}, so
 *       you can recover <i>asynchronously</i>, for example by calling a fallback service. Without it
 *       you would get a {@code CompletableFuture<CompletableFuture<T>>} and have to flatten it.</li>
 *   <li>{@code exceptionallyComposeAsync(fn[, executor])}: both of the above.</li>
 * </ul>
 * The function receives the failure, usually wrapped in a {@link CompletionException}; look at
 * {@code getCause()} for the original exception.
 *
 * <p>Status: Standard (new API in Java 12).
 *
 * @author Animesh Kumar Dubey
 */
public final class ExceptionallyExample {

    private ExceptionallyExample() {
    }

    /** The "primary service": fails for ids it does not know. */
    public static CompletableFuture<String> primaryLookup(int id) {
        return CompletableFuture.supplyAsync(() -> {
            if (id < 0) {
                throw new IllegalArgumentException("unknown id " + id);
            }
            return "primary:" + id;
        });
    }

    /** The "fallback service": another asynchronous call. */
    public static CompletableFuture<String> fallbackLookup(int id) {
        return CompletableFuture.supplyAsync(() -> "fallback:" + Math.abs(id));
    }

    /** Unwraps the CompletionException that async stages put around the real failure. */
    public static Throwable rootCause(Throwable failure) {
        return failure instanceof CompletionException && failure.getCause() != null ? failure.getCause() : failure;
    }

    /** {@code exceptionallyAsync}: recover with a value, computed on the given executor. */
    public static CompletableFuture<String> withDefault(int id, ExecutorService executor) {
        return primaryLookup(id).exceptionallyAsync(
                failure -> "default (" + rootCause(failure).getMessage() + ")", executor);
    }

    /** {@code exceptionallyCompose}: recover by starting ANOTHER asynchronous call. */
    public static CompletableFuture<String> withFallback(int id) {
        return primaryLookup(id).exceptionallyCompose(failure -> fallbackLookup(id));
    }

    /**
     * {@code exceptionallyComposeAsync}: the recovery function itself runs on the executor and
     * returns a stage; a failing fallback makes the whole result fail.
     */
    public static CompletableFuture<String> withFailingFallback(int id, ExecutorService executor) {
        return primaryLookup(id).exceptionallyComposeAsync(failure -> {
            CompletableFuture<String> broken = new CompletableFuture<>();
            broken.completeExceptionally(new IllegalStateException("fallback down too"));
            return broken;
        }, executor);
    }

    /** The Java 8 way, for contrast: compose by hand with handle + thenCompose (more noise). */
    public static CompletionStage<String> withFallbackJava8(int id) {
        return primaryLookup(id)
                .handle((value, failure) -> failure == null
                        ? CompletableFuture.completedFuture(value)
                        : fallbackLookup(id))
                .thenCompose(stage -> stage);
    }

    /** Prints the walkthrough; deterministic (no thread names are printed). */
    public static void demo(PrintStream out) {
        out.println("[STANDARD in Java 12] CompletableFuture.exceptionallyAsync / exceptionallyCompose(Async)");
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            out.println("withDefault(7)   = " + withDefault(7, executor).join());
            out.println("withDefault(-1)  = " + withDefault(-1, executor).join());
            out.println("withFallback(7)  = " + withFallback(7).join());
            out.println("withFallback(-3) = " + withFallback(-3).join());
            out.println("Java 8 style(-3) = " + withFallbackJava8(-3).toCompletableFuture().join());
            try {
                withFailingFallback(-1, executor).join();
            } catch (CompletionException e) {
                out.println("withFailingFallback(-1) failed: " + rootCause(e).getMessage());
            }
        } finally {
            executor.shutdown();
        }
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
