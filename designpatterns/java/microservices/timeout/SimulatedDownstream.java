package microservices.timeout;

/**
 * The in-process stand-in for a network call: it takes {@code durationMillis} on a
 * {@link ManualClock}. Given a shorter timeout, it advances the clock only by the timeout (that is
 * when the caller stopped waiting) and throws {@link CallTimeoutException}.
 *
 * @param <T> result type
 *
 * @author Animesh Kumar Dubey
 */
public final class SimulatedDownstream<T> implements Downstream<T> {

    private final ManualClock clock;
    private final long durationMillis;
    private final T value;
    private int calls;

    /**
     * Describes the call.
     *
     * @param clock the simulation clock
     * @param durationMillis how long the call takes, not negative
     * @param value what it answers
     * @throws IllegalArgumentException for a negative duration
     */
    public SimulatedDownstream(ManualClock clock, long durationMillis, T value) {
        if (durationMillis < 0) {
            throw new IllegalArgumentException("durationMillis must be >= 0");
        }
        this.clock = clock;
        this.durationMillis = durationMillis;
        this.value = value;
    }

    /**
     * Takes {@code durationMillis} of simulated time, or only {@code timeoutMillis} when that is
     * shorter (the caller stopped waiting), in which case the call times out.
     *
     * @param timeoutMillis how long the caller waits
     * @return the configured value
     * @throws CallTimeoutException when the call takes longer than {@code timeoutMillis}
     */
    @Override
    public T call(long timeoutMillis) {
        calls++;
        if (durationMillis > timeoutMillis) {
            clock.advance(timeoutMillis);
            throw new CallTimeoutException("no answer within " + timeoutMillis + " ms");
        }
        clock.advance(durationMillis);
        return value;
    }

    /**
     * How often the call was made.
     *
     * @return call count
     */
    public int calls() {
        return calls;
    }
}
