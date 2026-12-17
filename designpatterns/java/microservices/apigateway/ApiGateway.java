package microservices.apigateway;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * The single entry point in front of many services: the API Gateway pattern.
 *
 * <p>For each request the gateway
 * <ol>
 *   <li>assigns a request id ({@value #REQUEST_ID_HEADER}) so logs across services can be joined,
 *       keeping one the client already sent;</li>
 *   <li>picks the service with the {@link Router} (404 when nothing matches);</li>
 *   <li>forwards to that service's handler (502 if the service has no handler or the handler
 *       throws, so a backend bug never leaks a stack trace to clients);</li>
 *   <li>copies the request id onto the response.</li>
 * </ol>
 * Cross-cutting concerns (retries, circuit breaking, auth) are added by wrapping handlers, which
 * keeps this class small; see the integration tests for a retry + circuit breaker stack.
 *
 * @author Animesh Kumar Dubey
 */
public final class ApiGateway {

    /** Header that carries the correlation id. */
    public static final String REQUEST_ID_HEADER = "X-Request-Id";

    private final Router router;
    private final Map<String, ServiceHandler> handlers = new HashMap<>();
    private final Supplier<String> requestIds;

    /**
     * Creates a gateway with sequential request ids {@code req-1}, {@code req-2}, ...
     *
     * @param router route table
     */
    public ApiGateway(Router router) {
        this(router, sequentialIds());
    }

    /**
     * Creates a gateway with an injected id generator (deterministic in tests, UUIDs in production).
     *
     * @param router route table
     * @param requestIds produces a new id per request
     */
    public ApiGateway(Router router, Supplier<String> requestIds) {
        this.router = router;
        this.requestIds = requestIds;
    }

    private static Supplier<String> sequentialIds() {
        AtomicLong counter = new AtomicLong();
        return () -> "req-" + counter.incrementAndGet();
    }

    /**
     * Registers the handler for a service name used in the route table.
     *
     * @param service service name
     * @param handler its handler
     * @return this gateway, for chaining
     */
    public synchronized ApiGateway register(String service, ServiceHandler handler) {
        handlers.put(service, handler);
        return this;
    }

    /**
     * Routes and forwards one request.
     *
     * @param request incoming request
     * @return the backend response, or a 404/502 produced by the gateway; always carries the id header
     */
    public GatewayResponse handle(GatewayRequest request) {
        String requestId = request.headers().containsKey(REQUEST_ID_HEADER)
                ? request.headers().get(REQUEST_ID_HEADER)
                : requestIds.get();
        GatewayRequest forwarded = request.withHeader(REQUEST_ID_HEADER, requestId);

        Optional<String> service = router.resolve(request.path());
        GatewayResponse response;
        if (service.isEmpty()) {
            response = GatewayResponse.of(404, "no route for " + request.path());
        } else {
            ServiceHandler handler;
            synchronized (this) {
                handler = handlers.get(service.get());
            }
            if (handler == null) {
                response = GatewayResponse.of(502, "service unavailable: " + service.get());
            } else {
                try {
                    response = handler.handle(forwarded);
                } catch (RuntimeException e) {
                    response = GatewayResponse.of(502, "bad gateway: " + service.get());
                }
            }
        }
        return response.withHeader(REQUEST_ID_HEADER, requestId);
    }
}
