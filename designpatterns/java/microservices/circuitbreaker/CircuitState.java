package microservices.circuitbreaker;

/**
 * The three states of a {@link CircuitBreaker}.
 *
 * @author Animesh Kumar Dubey
 */
public enum CircuitState {
    /** Normal operation: calls go through, consecutive failures are counted. */
    CLOSED,
    /** Tripped: calls are rejected immediately until the reset timeout has passed. */
    OPEN,
    /** Probing: one trial call decides between CLOSED (success) and OPEN (failure). */
    HALF_OPEN
}
