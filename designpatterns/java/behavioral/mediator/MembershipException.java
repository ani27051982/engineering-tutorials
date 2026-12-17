package behavioral.mediator;

/**
 * Thrown when a user is, or is not, in the room against the rules.
 *
 * @author Animesh Kumar Dubey
 */
public final class MembershipException extends IllegalStateException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates the exception.
     *
     * @param message what went wrong
     */
    public MembershipException(String message) {
        super(message);
    }
}
