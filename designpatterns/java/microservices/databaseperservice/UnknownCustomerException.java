package microservices.databaseperservice;

/**
 * The customer service has no customer with that id.
 *
 * @author Animesh Kumar Dubey
 */
public final class UnknownCustomerException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates the exception.
     *
     * @param message what went wrong
     */
    public UnknownCustomerException(String message) {
        super(message);
    }
}
