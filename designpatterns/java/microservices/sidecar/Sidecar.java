package microservices.sidecar;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import microservices.apigateway.ApiGateway;
import microservices.apigateway.GatewayRequest;
import microservices.apigateway.GatewayResponse;
import microservices.apigateway.ServiceHandler;
import microservices.correlationid.CorrelationId;

/**
 * A proxy deployed next to an application that adds the cross-cutting concerns: the Sidecar pattern.
 *
 * <p>The application handler knows only its business. For every request the sidecar keeps or
 * creates a request id, injects {@code Authorization: Bearer <token>} from its configuration,
 * retries a failed {@code GET} once, and records per-route metrics and a log line. Because the
 * concerns live outside the app, {@link #reconfigure} changes them while the very same app object
 * keeps serving. In Kubernetes this is a second container in the pod (Envoy, Linkerd's proxy).
 *
 * <p>The sidecar is itself a {@link ServiceHandler}, so it can be registered with the API gateway or
 * placed behind any other router.
 *
 * @author Animesh Kumar Dubey
 */
public final class Sidecar implements ServiceHandler {

    /** Header carrying the platform credential. */
    public static final String AUTHORIZATION_HEADER = "Authorization";

    private final ServiceHandler app;
    private final Supplier<String> requestIds;
    private volatile SidecarConfig config;
    private final Map<String, int[]> metrics = new TreeMap<>();
    private final List<String> log = new ArrayList<>();

    /**
     * Wraps an application with request ids {@code req-1}, {@code req-2}, ...
     *
     * @param app the application handler; it is never modified
     * @param config the initial configuration
     */
    public Sidecar(ServiceHandler app, SidecarConfig config) {
        this(app, config, counter());
    }

    /**
     * Wraps an application.
     *
     * @param app the application handler; it is never modified
     * @param config the initial configuration
     * @param requestIds makes ids for requests that arrive without a valid one
     */
    public Sidecar(ServiceHandler app, SidecarConfig config, Supplier<String> requestIds) {
        this.app = app;
        this.config = config;
        this.requestIds = requestIds;
    }

    private static Supplier<String> counter() {
        AtomicInteger n = new AtomicInteger();
        return () -> "req-" + n.incrementAndGet();
    }

    /**
     * The configuration in force.
     *
     * @return the current configuration
     */
    public SidecarConfig config() {
        return config;
    }

    /**
     * Replaces the configuration; later requests use it and the app is untouched.
     *
     * @param newConfig the new configuration
     */
    public void reconfigure(SidecarConfig newConfig) {
        this.config = newConfig;
    }

    /**
     * Forwards the request to the app with the configured concerns. Never throws: a crash in the
     * app becomes {@code 502 app error: <message>}.
     *
     * @param request the incoming request
     * @return the app's response, carrying the request id
     */
    @Override
    public GatewayResponse handle(GatewayRequest request) {
        // Read the config once so one request never sees half of a reconfigure.
        SidecarConfig current = config;
        String requestId = header(request.headers(), ApiGateway.REQUEST_ID_HEADER);
        if (!CorrelationId.isValidCorrelationId(requestId)) {
            requestId = requestIds.get();
        }
        Map<String, String> headers = without(request.headers(), ApiGateway.REQUEST_ID_HEADER);
        headers.put(ApiGateway.REQUEST_ID_HEADER, requestId);
        if (!current.authToken().isEmpty()) {
            // The platform owns the credential, so it replaces whatever the caller sent.
            headers = without(headers, AUTHORIZATION_HEADER);
            headers.put(AUTHORIZATION_HEADER, "Bearer " + current.authToken());
        }
        GatewayRequest forwarded = new GatewayRequest(request.method(), request.path(), headers, request.body());

        // Only GET is retried: retrying a POST that failed after the app acted would do it twice.
        int maxAttempts = current.retryIdempotent() && request.method().equals("GET") ? 2 : 1;
        int attempts = 0;
        GatewayResponse response;
        do {
            attempts++;
            response = callApp(forwarded);
        } while (response.status() >= 500 && attempts < maxAttempts);

        record(request, requestId, response.status(), attempts);
        Map<String, String> out = without(response.headers(), ApiGateway.REQUEST_ID_HEADER);
        out.put(ApiGateway.REQUEST_ID_HEADER, requestId);
        return new GatewayResponse(response.status(), out, response.body());
    }

    private GatewayResponse callApp(GatewayRequest request) {
        try {
            return app.handle(request);
        } catch (RuntimeException e) {
            return GatewayResponse.of(502, "app error: " + e.getMessage());
        }
    }

    private synchronized void record(GatewayRequest request, String requestId, int status, int attempts) {
        String route = request.method() + " " + request.path();
        int[] counters = metrics.computeIfAbsent(route, k -> new int[2]);
        counters[0]++;
        if (status >= 500) {
            counters[1]++;
        }
        log.add(requestId + " " + logSafe(request.method()) + " " + logSafe(request.path()) + " -> " + status
                + " attempts=" + attempts);
    }

    private static String logSafe(String text) {
        // The caller chooses the path. Written raw, "/x\nreq-9 GET /admin -> 200" would add a line
        // to the log that no request ever made.
        StringBuilder safe = new StringBuilder();
        for (char c : text.toCharArray()) {
            if (c == ' ' || Character.isISOControl(c) || c == 0x2028 || c == 0x2029) { // the last two also end a line
                for (byte b : String.valueOf(c).getBytes(StandardCharsets.UTF_8)) {
                    safe.append(String.format("%%%02X", b));
                }
            } else {
                safe.append(c);
            }
        }
        return safe.toString();
    }

    /**
     * Counters per {@code "<METHOD> <path>"}, sorted by route.
     *
     * @return a snapshot of the metrics
     */
    public synchronized List<RouteMetrics> metrics() {
        List<RouteMetrics> out = new ArrayList<>();
        metrics.forEach((route, c) -> out.add(new RouteMetrics(route, c[0], c[1])));
        return out;
    }

    /**
     * One line per request: {@code "<id> <METHOD> <path> -> <status> attempts=<n>"}.
     *
     * @return a copy of the log
     */
    public synchronized List<String> log() {
        return List.copyOf(log);
    }

    private static String header(Map<String, String> headers, String name) {
        // Header names are case-insensitive; a client may send "x-request-id".
        for (Map.Entry<String, String> e : headers.entrySet()) {
            if (e.getKey().equalsIgnoreCase(name)) {
                return e.getValue();
            }
        }
        return null;
    }

    private static Map<String, String> without(Map<String, String> headers, String name) {
        Map<String, String> copy = new HashMap<>();
        headers.forEach((k, v) -> {
            if (!k.equalsIgnoreCase(name)) {
                copy.put(k, v);
            }
        });
        return copy;
    }

    /**
     * Runnable demo of the Sidecar lesson: the app contains business logic only; the sidecar next
     * to it adds the request id, injects the platform's auth token (replacing whatever the caller
     * sent), retries a failed GET once (never a POST), and keeps per-route metrics and a log. The
     * config is swapped at run time without touching the app; a null token is rejected.
     *
     * <p>Run from {@code designpatterns/java}: {@code make run CLASS=microservices.sidecar.Sidecar}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Sidecar ==");
        int[] calls = {0};
        ServiceHandler ordersApp = request -> {
            calls[0]++;
            // The app fails every other call of /flaky, so a single retry hides the blip.
            if (request.path().equals("/flaky") && calls[0] % 2 == 1) {
                return GatewayResponse.of(503, "busy");
            }
            return GatewayResponse.of(200, request.method() + " " + request.path() + " as "
                    + request.headers().get(AUTHORIZATION_HEADER));
        };
        Sidecar sidecar = new Sidecar(ordersApp, new SidecarConfig("s3cret", true));
        GatewayResponse r1 = sidecar.handle(GatewayRequest.get("/orders").withHeader(AUTHORIZATION_HEADER, "Bearer forged"));
        System.out.println("GET /orders (caller sent a forged token) -> " + r1.status() + " " + r1.body()
                + " [" + ApiGateway.REQUEST_ID_HEADER + ": " + r1.headers().get(ApiGateway.REQUEST_ID_HEADER) + "]");
        calls[0] = 0;
        GatewayResponse r2 = sidecar.handle(GatewayRequest.get("/flaky"));
        System.out.println("GET /flaky (app answers 503 then 200) -> " + r2.status() + " after " + calls[0] + " app calls");
        calls[0] = 0;
        GatewayResponse r3 = sidecar.handle(new GatewayRequest("POST", "/flaky", Map.of(), "{}"));
        System.out.println("POST /flaky -> " + r3.status() + " after " + calls[0] + " app call (POST is not retried)");
        // Same app instance, new platform settings: rotated token, retries off.
        sidecar.reconfigure(new SidecarConfig("rotated", false));
        System.out.println("reconfigure(rotated, no retry), GET /orders -> " + sidecar.handle(GatewayRequest.get("/orders")).body());
        System.out.println("metrics() -> " + sidecar.metrics());
        System.out.println("log() ->");
        for (String line : sidecar.log()) {
            System.out.println("  " + line);
        }
        try {
            new SidecarConfig(null, true);
        } catch (IllegalArgumentException e) {
            System.out.println("new SidecarConfig(null) -> error: " + e.getMessage());
        }
    }
}
