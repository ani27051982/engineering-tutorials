package microservices.eventsourcing;

/**
 * A command broke a business rule: unknown or closed account, overdraft,
 * invalid amount.
 *
 * @author Animesh Kumar Dubey
 */
public final class AccountException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates the exception.
     *
     * @param message which rule was broken
     */
    public AccountException(String message) {
        super(message);
    }
}
