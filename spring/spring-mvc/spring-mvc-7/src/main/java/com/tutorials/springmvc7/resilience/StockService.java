package com.tutorials.springmvc7.resilience;

import java.util.concurrent.atomic.AtomicInteger;

import com.tutorials.springmvc7.catalog.BookService;

import org.springframework.resilience.annotation.ConcurrencyLimit;
import org.springframework.resilience.annotation.Retryable;

/**
 * Stock lookups and a heavy "reindex" job, protected by Spring 7's resilience annotations.
 *
 * <p>Until Spring 6 this needed the separate Spring Retry project (and a third-party library for
 * bulkheads). Spring Framework 7 ships both in spring-context:
 * <ul>
 *   <li>{@link Retryable}: re-invokes the method when it throws one of the {@code includes}
 *       exceptions, up to {@code maxRetries} extra attempts with a back-off delay
 *       ({@code delay} x {@code multiplier}^n, optionally with jitter). The attributes ending in
 *       {@code String} accept {@code ${...}} placeholders, so the policy can come from
 *       configuration (see {@code catalog.properties}).</li>
 *   <li>{@link ConcurrencyLimit}: at most N concurrent invocations (a bulkhead). With
 *       {@code policy = REJECT}, extra callers fail fast with
 *       {@code InvocationRejectedException} instead of queueing.</li>
 * </ul>
 * Both work through a proxy, so they only apply to calls coming from OUTSIDE the bean (a method
 * calling another annotated method of the same object bypasses the proxy), and they need
 * {@code @EnableResilientMethods} (see {@link ResilienceConfig}).
 *
 * @author Animesh Kumar Dubey
 */
public class StockService {

    private final BookService books;
    private final WarehouseClient warehouse;

    /** Reindex runs completed, for the response message. */
    private final AtomicInteger reindexRuns = new AtomicInteger();

    /** How long one reindex takes (milliseconds); long enough for tests to overlap two calls. */
    private final long reindexMillis;

    /**
     * @param books         the catalogue (to fail fast with 404 for unknown ids)
     * @param warehouse     the flaky remote system
     * @param reindexMillis duration of one reindex run
     */
    public StockService(BookService books, WarehouseClient warehouse, long reindexMillis) {
        this.books = books;
        this.warehouse = warehouse;
        this.reindexMillis = reindexMillis;
    }

    /**
     * Copies in stock, retried on transient warehouse failures.
     *
     * <p>A 404 ({@code BookNotFoundException}) is NOT in {@code includes}, so it is never retried:
     * retrying a request that can never succeed only wastes time.
     *
     * @param bookId catalogue id
     * @return the stock level
     */
    @Retryable(includes = WarehouseUnavailableException.class,
            maxRetriesString = "${catalog.stock.max-retries:3}",
            delayString = "${catalog.stock.delay-ms:20}",
            multiplier = 2.0)
    public StockLevel stockFor(long bookId) {
        books.get(bookId); // throws BookNotFoundException for unknown ids (not retried)
        return new StockLevel(bookId, warehouse.copiesInStock(bookId));
    }

    /**
     * A long-running maintenance job that must never run twice at the same time.
     *
     * @return a message saying which run finished
     * @throws org.springframework.resilience.InvocationRejectedException when another reindex is
     *         already running
     */
    @ConcurrencyLimit(limit = 1, policy = ConcurrencyLimit.ThrottlePolicy.REJECT)
    public String reindex() {
        try {
            Thread.sleep(reindexMillis); // simulate the work
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt(); // keep the interrupt flag for the caller
        }
        return "reindex #" + reindexRuns.incrementAndGet() + " finished for " + books.count() + " books";
    }
}
