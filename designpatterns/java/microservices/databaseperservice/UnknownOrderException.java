package microservices.databaseperservice;

/** The order service has no order with that id. */
public final class UnknownOrderException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates the exception.
     *
     * @param message what went wrong
     */
    public UnknownOrderException(String message) {
        super(message);
    }
}
