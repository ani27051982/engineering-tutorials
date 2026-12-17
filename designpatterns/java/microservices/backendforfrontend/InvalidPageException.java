package microservices.backendforfrontend;

/** Pages are 1-based; a page below 1 is a client bug, not an empty page. */
public final class InvalidPageException extends IllegalArgumentException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates the exception.
     *
     * @param message what went wrong
     */
    public InvalidPageException(String message) {
        super(message);
    }
}
