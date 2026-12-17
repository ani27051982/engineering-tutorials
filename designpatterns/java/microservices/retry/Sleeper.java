package microservices.retry;

/**
 * Waits between attempts. Injected so tests record delays instead of really sleeping.
 *
 * @author Animesh Kumar Dubey
 */
@FunctionalInterface
public interface Sleeper {

    /**
     * Waits for the given time.
     *
     * @param millis milliseconds to wait, not negative
     */
    void sleep(long millis);

    /**
     * The production sleeper: {@link Thread#sleep(long)}. On interrupt it restores the interrupt
     * flag (so callers further up can still see it) and throws.
     *
     * @return a real sleeper
     */
    static Sleeper real() {
        return millis -> {
            try {
                Thread.sleep(millis);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("interrupted while waiting to retry", e);
            }
        };
    }
}
