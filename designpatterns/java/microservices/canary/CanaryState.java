package microservices.canary;

/**
 * Lifecycle of one canary release.
 *
 * @author Animesh Kumar Dubey
 */
public enum CanaryState {
    /** Created, 0 percent. */
    PENDING,
    /** At 1, 5, 25 or 50 percent and watched. */
    RUNNING,
    /** At 100 percent: the canary has replaced stable and is no longer watched. */
    COMPLETE,
    /** Back to 0 percent, automatically or by hand; a finished release. */
    ROLLED_BACK
}
