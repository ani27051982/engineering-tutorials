package microservices.healthcheck;

/**
 * A component's latest result as shown in a report.
 *
 * @param name component name
 * @param status UP or DOWN
 * @param critical whether a DOWN makes the whole service DOWN
 * @param details the check's details
 *
 * @author Animesh Kumar Dubey
 */
public record ComponentHealth(String name, HealthStatus status, boolean critical, String details) {
}
