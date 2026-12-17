package microservices.correlationid;

/**
 * A service's own code, which also receives the per-request {@link
 * RequestContext}.
 *
 * @author Animesh Kumar Dubey
 */
@FunctionalInterface
public interface ContextHandler {

    /**
     * Handles one request.
     *
     * @param request the request, already carrying the correlation id header
     * @param context the correlation id plus logging and downstream-call helpers
     * @return the response
     */
    Response handle(Request request, RequestContext context);
}
