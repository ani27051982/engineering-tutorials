package microservices.healthcheck;

/**
 * One check's answer. A check answers UP or DOWN; anything other than UP counts as DOWN.
 *
 * @param status the component's status
 * @param details free text for operators (why it is down, pool usage, ...)
 *
 * @author Animesh Kumar Dubey
 */
public record CheckResult(HealthStatus status, String details) {

    /**
     * A healthy result.
     *
     * @param details free text
     * @return an UP result
     */
    public static CheckResult up(String details) {
        return new CheckResult(HealthStatus.UP, details);
    }

    /**
     * An unhealthy result.
     *
     * @param details why it is down
     * @return a DOWN result
     */
    public static CheckResult down(String details) {
        return new CheckResult(HealthStatus.DOWN, details);
    }
}
