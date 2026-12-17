package microservices.canary;

/**
 * Requests and failed requests of one version.
 *
 * @param requests requests recorded
 * @param errors requests that failed (status 500 or more, or a thrown error)
 */
public record VersionMetrics(int requests, int errors) {
}
