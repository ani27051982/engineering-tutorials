package microservices.backendforfrontend;

/**
 * No product has this id.
 *
 * @author Animesh Kumar Dubey
 */
public final class UnknownProductException extends IllegalArgumentException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates the exception.
     *
     * @param message what went wrong
     */
    public UnknownProductException(String message) {
        super(message);
    }
}
