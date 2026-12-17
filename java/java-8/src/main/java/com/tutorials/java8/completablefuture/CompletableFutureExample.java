package com.tutorials.java8.completablefuture;

import java.io.PrintStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;

/**
 * {@link CompletableFuture} (JEP 155 "Concurrency Updates", Standard in Java 8): a future you can
 * <em>compose</em>.
 *
 * <p><strong>Problem solved:</strong> a plain {@code Future} only offers a blocking {@code get()}.
 * To run step B after step A you had to block a thread waiting for A. {@code CompletableFuture}
 * lets you describe the whole flow up front:
 * <ul>
 *   <li>{@code supplyAsync}/{@code runAsync}: start work (pass your own Executor in real code; the
 *       default is the shared ForkJoinPool.commonPool, which should not run blocking I/O).</li>
 *   <li>{@code thenApply}: transform the result (like {@code map}).</li>
 *   <li>{@code thenCompose}: chain another async step that itself returns a future (like
 *       {@code flatMap}).</li>
 *   <li>{@code thenCombine}: join two independent futures.</li>
 *   <li>{@code allOf}/{@code anyOf}: wait for many.</li>
 *   <li>{@code exceptionally}/{@code handle}/{@code whenComplete}: recover from or observe failures.</li>
 * </ul>
 * {@code join()} throws an unchecked {@link CompletionException}; {@code get()} throws the checked
 * {@link ExecutionException}. Both wrap the original cause.
 *
 * @author Animesh Kumar Dubey
 */
public final class CompletableFutureExample {

    private CompletableFutureExample() {
    }

    /**
     * Pretend remote call: price of a product in cents.
     *
     * @param product the product name
     * @return the price; throws for unknown products
     */
    static int fetchPrice(String product) {
        switch (product) {
            case "book":
                return 1_200;
            case "pen":
                return 150;
            default:
                throw new IllegalArgumentException("unknown product " + product);
        }
    }

    /**
     * Pretend remote call: tax rate in percent for a country.
     *
     * @param country the country code
     * @return the tax rate
     */
    static int fetchTaxPercent(String country) {
        return "DE".equals(country) ? 19 : 10;
    }

    /**
     * thenApply + thenCombine: price and tax are fetched concurrently, then combined.
     *
     * @param product the product
     * @param country the country code
     * @param executor where to run the async steps
     * @return gross price in cents
     */
    public static CompletableFuture<Integer> grossPrice(String product, String country, ExecutorService executor) {
        CompletableFuture<Integer> price = CompletableFuture.supplyAsync(() -> fetchPrice(product), executor);
        CompletableFuture<Integer> tax = CompletableFuture.supplyAsync(() -> fetchTaxPercent(country), executor);
        // thenCombine waits for both, then applies the BiFunction.
        return price.thenCombine(tax, (p, t) -> p + p * t / 100);
    }

    /**
     * thenCompose chains a step that is itself asynchronous, without nesting futures.
     *
     * @param productId an id such as "p-book"
     * @param executor where to run the async steps
     * @return a future price label
     */
    public static CompletableFuture<String> lookupThenPrice(String productId, ExecutorService executor) {
        return CompletableFuture.supplyAsync(() -> productId.substring(2), executor) // "p-book" -> "book"
                .thenCompose(name -> CompletableFuture.supplyAsync(() -> name + "=" + fetchPrice(name), executor));
    }

    /**
     * exceptionally recovers from a failure with a fallback value.
     *
     * @param product the product (unknown ones fail)
     * @param executor where to run the async step
     * @return the price, or -1 when the lookup failed
     */
    public static CompletableFuture<Integer> priceOrFallback(String product, ExecutorService executor) {
        return CompletableFuture.supplyAsync(() -> fetchPrice(product), executor)
                .exceptionally(ex -> -1); // ex is a CompletionException wrapping the real cause
    }

    /**
     * handle sees both outcomes (result or exception) and maps either to a value.
     *
     * @param product the product
     * @param executor where to run the async step
     * @return "ok:&lt;price&gt;" or "failed:&lt;cause message&gt;"
     */
    public static CompletableFuture<String> describeOutcome(String product, ExecutorService executor) {
        return CompletableFuture.supplyAsync(() -> fetchPrice(product), executor)
                .handle((value, ex) -> ex == null ? "ok:" + value : "failed:" + ex.getCause().getMessage());
    }

    /**
     * allOf waits for every future; the results are then read with join (which no longer blocks).
     *
     * @param products products to price
     * @param executor where to run the async steps
     * @return prices in the same order as the products
     */
    public static List<Integer> priceAll(List<String> products, ExecutorService executor) {
        List<CompletableFuture<Integer>> futures = products.stream()
                .map(p -> CompletableFuture.supplyAsync(() -> fetchPrice(p), executor))
                .collect(Collectors.toList());
        CompletableFuture.allOf(futures.toArray(new CompletableFuture<?>[0])).join();
        return futures.stream().map(CompletableFuture::join).collect(Collectors.toList());
    }

    /**
     * Shows how join and get wrap a failure differently.
     *
     * @return the wrapper type thrown by join and by get, and the root cause type
     */
    public static String joinVersusGet() {
        CompletableFuture<Integer> failed = new CompletableFuture<>();
        failed.completeExceptionally(new IllegalStateException("boom"));
        String joinType;
        try {
            failed.join();
            joinType = "none";
        } catch (CompletionException e) {
            joinType = "CompletionException(cause=" + e.getCause().getClass().getSimpleName() + ")";
        }
        String getType;
        try {
            failed.get();
            getType = "none";
        } catch (ExecutionException e) {
            getType = "ExecutionException(cause=" + e.getCause().getClass().getSimpleName() + ")";
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            getType = "interrupted";
        }
        return "join -> " + joinType + ", get -> " + getType;
    }

    /**
     * A future can be completed manually, which is how callback APIs are adapted.
     *
     * @return the value observed by a dependent stage
     */
    public static String manualCompletion() {
        CompletableFuture<String> promise = new CompletableFuture<>();
        List<String> seen = new ArrayList<>();
        // Registered before completion; runs in the completing thread when complete() is called.
        CompletableFuture<Void> printed = promise.thenAccept(seen::add);
        promise.complete("delivered");
        printed.join();
        return "dependent stage saw " + seen + ", isDone=" + promise.isDone();
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("== CompletableFuture (JEP 155, Standard in Java 8) ==");
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            out.println("grossPrice(book, DE) = " + grossPrice("book", "DE", pool).join());
            out.println("lookupThenPrice(p-pen) = " + lookupThenPrice("p-pen", pool).join());
            out.println("priceOrFallback(lamp) = " + priceOrFallback("lamp", pool).join());
            out.println("describeOutcome(pen) = " + describeOutcome("pen", pool).join()
                    + ", describeOutcome(lamp) = " + describeOutcome("lamp", pool).join());
            out.println("priceAll(book, pen, book) = " + priceAll(Arrays.asList("book", "pen", "book"), pool));
            out.println(joinVersusGet());
            out.println(manualCompletion());
        } finally {
            pool.shutdown(); // always release the threads you created
        }
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
