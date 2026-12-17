package microservices.timeout;

import java.util.function.LongSupplier;

/**
 * A millisecond clock moved by hand, so simulated calls can "take" time without
 * sleeping.
 *
 * @author Animesh Kumar Dubey
 */
public final class ManualClock implements LongSupplier {

    private long now;

    /**
     * Creates a clock.
     *
     * @param startMillis the initial time
     */
    public ManualClock(long startMillis) {
        this.now = startMillis;
    }

    /**
     * The current simulated time.
     *
     * @return milliseconds since the clock's origin
     */
    @Override
    public synchronized long getAsLong() {
        return now;
    }

    /**
     * Moves time forward.
     *
     * @param millis milliseconds to add
     */
    public synchronized void advance(long millis) {
        now += millis;
    }

    /**
     * Jumps to an absolute time.
     *
     * @param millis the new time
     */
    public synchronized void set(long millis) {
        now = millis;
    }
}
