package microservices.healthcheck;

/**
 * Health of one component or of the whole service.
 *
 * @author Animesh Kumar Dubey
 */
public enum HealthStatus {
    /** Everything works. */
    UP,
    /** Only for the aggregate: a non-critical component is down; still serving. */
    DEGRADED,
    /** Not working (for the aggregate: a critical component is down). */
    DOWN
}
