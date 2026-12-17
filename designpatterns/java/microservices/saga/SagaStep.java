package microservices.saga;

/**
 * One local transaction of a saga plus the action that semantically undoes it.
 *
 * <p>Compensation is not a database rollback: the step's effect was committed and possibly seen
 * by others, so the compensation is a new business action (refund, release stock). It should be
 * idempotent because a crashed orchestrator may run it again.
 *
 * @author Animesh Kumar Dubey
 */
public interface SagaStep {

    /**
     * Step name used in the log.
     *
     * @return the name
     */
    String name();

    /** Performs the step; throwing marks the step as failed. */
    void execute();

    /** Undoes a step that completed successfully. */
    void compensate();

    /**
     * Builds a step from two lambdas.
     *
     * @param name step name
     * @param action forward action
     * @param compensation undo action
     * @return the step
     */
    static SagaStep of(String name, Runnable action, Runnable compensation) {
        return new SagaStep() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public void execute() {
                action.run();
            }

            @Override
            public void compensate() {
                compensation.run();
            }
        };
    }
}
