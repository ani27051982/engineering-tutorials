package microservices.sidecar;

/**
 * Counters for one route.
 *
 * @param route {@code "<METHOD> <path>"}
 * @param count requests seen (a retried request counts once)
 * @param errors requests whose final status was 500 or more
 */
public record RouteMetrics(String route, int count, int errors) {
}
