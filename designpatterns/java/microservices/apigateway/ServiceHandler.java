package microservices.apigateway;

/**
 * A backend service as seen by the gateway (in-process in this tutorial).
 *
 * @author Animesh Kumar Dubey
 */
@FunctionalInterface
public interface ServiceHandler {

    /**
     * Handles one request.
     *
     * @param request the forwarded request (already carries the request id header)
     * @return the response
     */
    GatewayResponse handle(GatewayRequest request);
}
