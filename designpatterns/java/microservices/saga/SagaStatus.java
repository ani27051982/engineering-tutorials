package microservices.saga;

/**
 * Outcome of a saga run.
 *
 * @author Animesh Kumar Dubey
 */
public enum SagaStatus {
    /** Every step succeeded. */
    COMPLETED,
    /** A step failed and every earlier step was compensated. */
    COMPENSATED,
    /** A step failed and at least one compensation also failed: needs a human or a retry job. */
    COMPENSATION_FAILED
}
