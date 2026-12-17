package microservices.healthcheck;

import java.util.Map;

/**
 * What a probe endpoint returns.
 *
 * @param status overall status
 * @param httpStatus 200 or 503
 * @param components per-component results by name, sorted (empty for liveness)
 *
 * @author Animesh Kumar Dubey
 */
public record HealthReport(HealthStatus status, int httpStatus, Map<String, ComponentHealth> components) {

    /**
     * Makes the component map unmodifiable.
     *
     * @param status overall status
     * @param httpStatus 200 or 503
     * @param components per-component results
     */
    public HealthReport {
        components = Map.copyOf(components);
    }
}
