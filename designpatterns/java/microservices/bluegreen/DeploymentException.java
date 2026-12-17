package microservices.bluegreen;

/**
 * A deploy, switch or rollback that is not allowed right now.
 *
 * @author Animesh Kumar Dubey
 */
public final class DeploymentException extends IllegalStateException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates the exception.
     *
     * @param message what was refused and why
     */
    public DeploymentException(String message) {
        super(message);
    }
}
