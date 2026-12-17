package microservices.servicediscovery;

/**
 * The service has instances, but every one of them has expired.
 *
 * @author Animesh Kumar Dubey
 */
public final class NoHealthyInstanceException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates the exception.
     *
     * @param service service name
     */
    public NoHealthyInstanceException(String service) {
        super("every instance of '" + service + "' has expired");
    }
}
