package microservices.retry;

/**
 * Settings for {@link RetryPolicy}, mirroring the {@code config} object of {@code retry.json}.
 *
 * <p>The wait before retry {@code i} (0-based: after the {@code i+1}-th failed attempt) is
 * {@code min(baseDelayMillis * multiplier^i, maxDelayMillis)}.
 *
 * @param maxAttempts total attempts including the first, at least 1
 * @param baseDelayMillis first wait in milliseconds, not negative
 * @param multiplier growth factor per retry, at least 1
 * @param maxDelayMillis cap on any single wait, at least {@code baseDelayMillis}
 *
 * @author Animesh Kumar Dubey
 */
public record RetryConfig(int maxAttempts, long baseDelayMillis, long multiplier, long maxDelayMillis) {

    /**
     * Validates the settings.
     *
     * @param maxAttempts total attempts including the first
     * @param baseDelayMillis first wait
     * @param multiplier growth factor
     * @param maxDelayMillis cap on a wait
     * @throws IllegalArgumentException for invalid settings
     */
    public RetryConfig {
        if (maxAttempts < 1 || baseDelayMillis < 0 || multiplier < 1 || maxDelayMillis < baseDelayMillis) {
            throw new IllegalArgumentException("invalid retry config");
        }
    }

    /**
     * The wait before retry number {@code retryIndex} (0-based). Computed by repeated
     * multiplication that stops at the cap, so it cannot overflow even for huge indices.
     *
     * @param retryIndex 0 for the wait after the first failure
     * @return delay in milliseconds, at most {@code maxDelayMillis}
     */
    public long delayFor(int retryIndex) {
        long delay = baseDelayMillis;
        for (int i = 0; i < retryIndex && delay < maxDelayMillis; i++) {
            // Compare before multiplying: delay * multiplier > max  <=>  delay > max / multiplier.
            if (delay > maxDelayMillis / multiplier) {
                return maxDelayMillis;
            }
            delay *= multiplier;
        }
        return Math.min(delay, maxDelayMillis);
    }
}
