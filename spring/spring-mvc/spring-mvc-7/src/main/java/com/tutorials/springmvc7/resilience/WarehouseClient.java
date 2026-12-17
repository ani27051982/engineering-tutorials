package com.tutorials.springmvc7.resilience;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * Stand-in for a remote warehouse system that is sometimes unavailable.
 *
 * <p>Real remote calls fail now and then (timeouts, restarts, overloaded servers). To make that
 * reproducible in a tutorial, {@link #failNextCalls(int)} programs how many of the following calls
 * throw {@link WarehouseUnavailableException}; {@link #calls()} counts every attempt so tests can
 * see the retries happen.
 *
 * @author Animesh Kumar Dubey
 */
public class WarehouseClient {

    /** Calls still to fail. Atomic: concurrent requests may call the client. */
    private final AtomicInteger failuresLeft = new AtomicInteger();

    /** Every attempt, failed or not. */
    private final AtomicInteger calls = new AtomicInteger();

    /**
     * Copies on the shelf for a book. Deterministic: (id * 7) mod 10, so tests know the answer.
     *
     * @param bookId catalogue id
     * @return copies in stock
     * @throws WarehouseUnavailableException while programmed failures remain
     */
    public int copiesInStock(long bookId) {
        calls.incrementAndGet();
        // getAndUpdate: decrement only while positive, in one atomic step.
        if (failuresLeft.getAndUpdate(n -> n > 0 ? n - 1 : 0) > 0) {
            throw new WarehouseUnavailableException("warehouse did not answer for book " + bookId);
        }
        return (int) ((bookId * 7) % 10);
    }

    /**
     * Makes the next {@code count} calls fail.
     *
     * @param count number of failures to simulate
     */
    public void failNextCalls(int count) {
        failuresLeft.set(count);
    }

    /** @return number of calls made so far */
    public int calls() {
        return calls.get();
    }

    /** Clears the call counter and pending failures (used between tests). */
    public void reset() {
        calls.set(0);
        failuresLeft.set(0);
    }
}
