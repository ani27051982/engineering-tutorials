package support;

import java.util.function.BooleanSupplier;

/**
 * Polls a condition for a short time; for asynchronous effects such as an observation that
 * stops right after the HTTP response has been sent.
 *
 * @author Animesh Kumar Dubey
 */
public final class Waits {

    private Waits() {
    }

    /**
     * Returns as soon as {@code condition} is true, or after 5 seconds (the test's own assertion
     * then reports what is wrong).
     *
     * @param condition the condition to wait for
     */
    public static void until(BooleanSupplier condition) {
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) {
            try {
                Thread.sleep(10);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }
}
