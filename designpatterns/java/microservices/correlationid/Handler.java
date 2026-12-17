package microservices.correlationid;

/**
 * A service as its callers see it: request in, response out.
 *
 * @author Animesh Kumar Dubey
 */
@FunctionalInterface
public interface Handler {

    /**
     * Handles one request.
     *
     * @param request the request
     * @return the response
     */
    Response handle(Request request);
}
