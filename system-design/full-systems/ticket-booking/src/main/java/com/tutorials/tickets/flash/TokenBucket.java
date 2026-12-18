// Author: Animesh Kumar Dubey
package com.tutorials.tickets.flash;

/**
 * A token bucket: {@code capacity} requests at once, refilled at {@code ratePerSec}.
 * Not thread-safe on its own; {@link RateLimiter} guards each bucket.
 *
 * @author Animesh Kumar Dubey
 */
public final class TokenBucket {

    private final double capacity;
    private final double ratePerSec;
    private double tokens;
    private long last;

    /**
     * @param capacity   burst size
     * @param ratePerSec refill rate
     * @param now        microseconds (the bucket starts full)
     */
    public TokenBucket(double capacity, double ratePerSec, long now) {
        this.capacity = capacity;
        this.ratePerSec = ratePerSec;
        this.tokens = capacity;
        this.last = now;
    }

    /**
     * @param now microseconds
     * @return true if a token was taken
     */
    public boolean tryTake(long now) {
        if (now > last) {
            tokens = Math.min(capacity, tokens + (now - last) * ratePerSec / 1e6);
            last = now;
        }
        if (tokens >= 1) {
            tokens -= 1;
            return true;
        }
        return false;
    }

    /**
     * @param now microseconds
     * @return true if the bucket is full again (it can be forgotten)
     */
    public boolean full(long now) {
        return tokens + (now - last) * ratePerSec / 1e6 >= capacity;
    }
}
