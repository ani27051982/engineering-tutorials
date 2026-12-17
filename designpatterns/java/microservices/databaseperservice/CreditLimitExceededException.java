package microservices.databaseperservice;

/**
 * A reservation would take the customer over their credit limit.
 *
 * @author Animesh Kumar Dubey
 */
public final class CreditLimitExceededException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates the exception.
     *
     * @param message what went wrong
     */
    public CreditLimitExceededException(String message) {
        super(message);
    }
}
