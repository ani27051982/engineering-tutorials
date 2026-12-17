package microservices.servicediscovery;

/**
 * No instance of the service is registered at all.
 *
 * @author Animesh Kumar Dubey
 */
public final class UnknownServiceException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates the exception.
     *
     * @param service service name
     */
    public UnknownServiceException(String service) {
        super("no instance of '" + service + "' is registered");
    }
}
