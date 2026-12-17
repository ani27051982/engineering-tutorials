package microservices.cqrs;

/**
 * The write model refused a command; no event was recorded.
 *
 * @author Animesh Kumar Dubey
 */
public final class CommandRejectedException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates the exception.
     *
     * @param message why the command was refused
     */
    public CommandRejectedException(String message) {
        super(message);
    }
}
