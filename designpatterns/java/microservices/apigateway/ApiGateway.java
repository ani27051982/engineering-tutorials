package microservices.apigateway;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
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
        // Header names are case-insensitive: "x-request-id" must not travel next to a second id.
        Map<String, String> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        headers.putAll(request.headers());
        String requestId = headers.remove(REQUEST_ID_HEADER);
        if (requestId == null || requestId.isEmpty()) {
            requestId = requestIds.get();
        }
        headers.put(REQUEST_ID_HEADER, requestId);
        GatewayRequest forwarded = new GatewayRequest(request.method(), request.path(), headers, request.body());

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
        Map<String, String> responseHeaders = new HashMap<>(response.headers());
        responseHeaders.keySet().removeIf(REQUEST_ID_HEADER::equalsIgnoreCase); // a service may spell it otherwise
        responseHeaders.put(REQUEST_ID_HEADER, requestId);
        return new GatewayResponse(response.status(), responseHeaders, response.body());
    }

    /**
     * Runnable demo of the API Gateway lesson, fully in-process (no socket is opened): one entry
     * point routes by longest path prefix to registered service handlers, stamps every request and
     * response with a request id (or keeps the caller's), and turns a missing route, a missing
     * service and a crashing service into 404 / 502 responses. A malformed route is rejected.
     * {@link HttpGatewayServer} puts the same gateway behind real HTTP; the integration tests use it.
     *
     * <p>Run from {@code designpatterns/java}: {@code make run CLASS=microservices.apigateway.ApiGateway}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== API Gateway (in-process) ==");
        Router router = new Router()
                .addRoute("/users", "user-service")
                .addRoute("/users/admin", "admin-service")
                .addRoute("/orders", "order-service")
                .addRoute("/reports", "report-service");
        // A fixed id sequence keeps the demo output identical on every run.
        AtomicLong ids = new AtomicLong();
        ApiGateway gateway = new ApiGateway(router, () -> "req-" + ids.incrementAndGet())
                .register("user-service", req -> GatewayResponse.of(200, "user-service saw " + req.path()
                        + " id=" + req.headers().get(REQUEST_ID_HEADER)))
                .register("admin-service", req -> GatewayResponse.of(200, "admin-service saw " + req.path()))
                .register("order-service", req -> {
                    throw new IllegalStateException("database down");
                });
        String[] paths = {"/users/42", "/users/admin/audit", "/usersettings", "/orders/7", "/reports/daily"};
        for (String path : paths) {
            GatewayResponse r = gateway.handle(GatewayRequest.get(path));
            System.out.println("GET " + path + " -> " + r.status() + " " + r.body() + " [" + REQUEST_ID_HEADER + ": "
                    + r.headers().get(REQUEST_ID_HEADER) + "]");
        }
        // A caller that already has an id (for example from an upstream proxy) keeps it end to end.
        GatewayResponse traced = gateway.handle(GatewayRequest.get("/users/1").withHeader(REQUEST_ID_HEADER, "abc-123"));
        System.out.println("GET /users/1 with " + REQUEST_ID_HEADER + ": abc-123 -> " + traced.status() + " "
                + traced.body());
        try {
            new Router().addRoute("users/", "x");
        } catch (IllegalArgumentException e) {
            System.out.println("addRoute(\"users/\") -> error: " + e.getMessage());
        }
    }
}
