package microservices.timeout;

/**
 * A downstream call that is given a timeout and promises not to take longer (a real one passes it
 * on as a socket or RPC deadline).
 *
 * @param <T> result type
 *
 * @author Animesh Kumar Dubey
 */
@FunctionalInterface
public interface Downstream<T> {

    /**
     * Makes the call.
     *
     * @param timeoutMillis the most time the call may take
     * @return the answer
     * @throws CallTimeoutException if no answer arrived in time
     */
    T call(long timeoutMillis);
}
