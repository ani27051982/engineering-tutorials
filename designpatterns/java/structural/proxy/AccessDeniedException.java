package structural.proxy;

/**
 * Thrown by {@link AccessControlProxy} when the caller's role may not read.
 *
 * @author Animesh Kumar Dubey
 */
public final class AccessDeniedException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates the exception.
     *
     * @param message which role was refused
     */
    public AccessDeniedException(String message) {
        super(message);
    }
}
