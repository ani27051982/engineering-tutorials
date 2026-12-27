package com.tutorials.architectures.http;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.tutorials.architectures.metrics.Metrics;
import com.tutorials.architectures.shared.DependencyException;
import com.tutorials.architectures.tracing.Span;
import com.tutorials.architectures.tracing.TraceContext;
import com.tutorials.architectures.tracing.Tracer;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * A small JSON-over-HTTP server on the JDK's {@code com.sun.net.httpserver}, used by every
 * process of the lesson: the public shop API (one per deployment mode) and each microservice.
 *
 * <p>What every request gets, without the handlers doing anything:
 * <ul>
 *   <li>routing by method and path pattern ({@code /reservations/{id}/release});</li>
 *   <li>an {@code X-Request-Id} (the caller's, or a new one) echoed in the response and in the
 *       log line, and available to outgoing RPCs through {@link #currentRequestId()};</li>
 *   <li>a server span: the caller's {@code traceparent} is continued (or a trace is started),
 *       made current for the handler, returned in the response's {@code traceparent} header;</li>
 *   <li>metrics: {@code http_requests_total{service,route,status}} and the latency histogram
 *       {@code http_request_latency_seconds{service,route}} (route = the pattern, so the label
 *       set stays small), plus one optional extra label (the shop's {@code mode});</li>
 *   <li>one structured JSON log line;</li>
 *   <li>errors mapped to statuses: bad input 400, unknown 404, conflict 409, dependency
 *       unavailable 503, dependency timeout 504;</li>
 *   <li>injectable faults ({@link Faults}) for the failure tests.</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public final class JsonHttpServer {

    static {
        // The JDK server writes headers and body separately; with Nagle's algorithm on, the
        // second write waits for the client's delayed ACK (about 40 ms per keep-alive request).
        if (System.getProperty("sun.net.httpserver.nodelay") == null) {
            System.setProperty("sun.net.httpserver.nodelay", "true");
        }
        // Off by default in the JDK server: half a body would hold a thread for ever.
        if (System.getProperty("sun.net.httpserver.maxReqTime") == null) {
            System.setProperty("sun.net.httpserver.maxReqTime", "10"); // seconds, body included
        }
    }

    /**
     * One request.
     *
     * @param method     HTTP method
     * @param path       the path, still percent-encoded
     * @param route      the matched pattern
     * @param params     path parameters by name
     * @param query      query parameters (first value of each)
     * @param body       the body as text
     * @param headerOf   header lookup (case-insensitive)
     */
    public record Request(String method, String path, String route, Map<String, String> params,
                          Map<String, String> query, String body, Function<String, String> headerOf) {

        /**
         * A path parameter.
         *
         * @param name its name in the pattern
         * @return the value
         */
        public String param(String name) {
            return params.get(name);
        }

        /** @return the body as a JSON object ({@code {}} when empty) */
        public Map<String, Object> json() {
            return Json.parseObject(body);
        }
    }

    /**
     * One response.
     *
     * @param status  HTTP status
     * @param body    a Map or List (sent as JSON) or a String (sent as text/plain)
     * @param headers extra headers
     */
    public record Response(int status, Object body, Map<String, String> headers) {

        /**
         * 200 with a JSON body.
         *
         * @param body the body
         * @return the response
         */
        public static Response ok(Object body) {
            return new Response(200, body, Map.of());
        }

        /**
         * Any status with a JSON body.
         *
         * @param status the status
         * @param body   the body
         * @return the response
         */
        public static Response of(int status, Object body) {
            return new Response(status, body, Map.of());
        }
    }

    /** Handles one route. */
    @FunctionalInterface
    public interface Handler {
        /**
         * Handles a request.
         *
         * @param request the request
         * @return the response
         * @throws Exception mapped to a status by the server
         */
        Response handle(Request request) throws Exception;
    }

    /**
     * Faults a test can inject into this process.
     */
    public static final class Faults {
        private volatile boolean down;
        private final AtomicLong failNext = new AtomicLong();
        private final AtomicLong dropResponseNext = new AtomicLong();
        private volatile long delayMs;

        /** @param down true: answer 503 to everything but {@code /health} (an overloaded or broken process) */
        public void setDown(boolean down) {
            this.down = down;
        }

        /** @param n answer the next n requests with 503 without running them */
        public void failNext(long n) {
            failNext.set(n);
        }

        /** @param n run the next n requests, then answer 503 as if the response was lost on the way back */
        public void dropResponseNext(long n) {
            dropResponseNext.set(n);
        }

        /** @param ms really wait this long before handling each request */
        public void setDelayMs(long ms) {
            this.delayMs = Math.max(0, ms);
        }

        /** @return true when the process refuses work */
        public boolean down() {
            return down;
        }

        boolean takeFail() {
            return failNext.getAndUpdate(v -> v > 0 ? v - 1 : 0) > 0;
        }

        boolean takeDrop() {
            return dropResponseNext.getAndUpdate(v -> v > 0 ? v - 1 : 0) > 0;
        }
    }

    private record Route(String method, String pattern, String[] parts, Handler handler) {
    }

    private static final ThreadLocal<String> REQUEST_ID = new ThreadLocal<>();
    private static final AtomicLong REQUEST_IDS = new AtomicLong();

    private final String service;
    private final HttpServer server;
    private final ExecutorService executor;
    private final Metrics metrics;
    private final Tracer tracer;
    private final Consumer<String> log;
    private final List<Route> routes = new ArrayList<>();
    private final Faults faults = new Faults();
    private volatile String extraLabel;
    private volatile Function<Request, String> extraLabelValue;

    /**
     * Creates and binds (does not start) a server on 127.0.0.1.
     *
     * @param service label of this process in metrics, logs and spans
     * @param port    TCP port; 0 picks a free one
     * @param threads worker threads
     * @param metrics registry
     * @param tracer  tracer (null: no spans)
     * @param log     receives one JSON line per request
     * @throws IOException if the port cannot be bound
     */
    public JsonHttpServer(String service, int port, int threads, Metrics metrics, Tracer tracer, Consumer<String> log)
            throws IOException {
        this.service = service;
        this.metrics = metrics;
        this.tracer = tracer;
        this.log = log;
        this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 128);
        this.executor = Executors.newFixedThreadPool(threads, r -> {
            Thread t = new Thread(r, service + "-http");
            t.setDaemon(true);
            return t;
        });
        server.setExecutor(executor);
        server.createContext("/", this::serve);
    }

    /**
     * Adds a label to the request metrics, computed per request.
     *
     * @param name  label name
     * @param value computes the value
     * @return this
     */
    public JsonHttpServer label(String name, Function<Request, String> value) {
        this.extraLabel = name;
        this.extraLabelValue = value;
        return this;
    }

    /**
     * Registers a route.
     *
     * @param method  GET, POST, ...
     * @param pattern for example {@code /products/{sku}}
     * @param handler the handler
     * @return this
     */
    public JsonHttpServer route(String method, String pattern, Handler handler) {
        routes.add(new Route(method, pattern, pattern.split("/"), handler));
        return this;
    }

    /** @return the faults of this process */
    public Faults faults() {
        return faults;
    }

    /** @return the service label */
    public String service() {
        return service;
    }

    /** Starts serving. */
    public void start() {
        server.start();
    }

    /** Stops serving (open connections are closed) and its threads. */
    public void stop() {
        server.stop(0);
        executor.shutdownNow();
    }

    /** @return the bound port */
    public int port() {
        return server.getAddress().getPort();
    }

    /** @return the base URL, for example {@code http://127.0.0.1:41234} */
    public String baseUrl() {
        return "http://127.0.0.1:" + port();
    }

    /** @return the request id of the request the calling thread is handling, or null */
    public static String currentRequestId() {
        return REQUEST_ID.get();
    }

    private void serve(HttpExchange ex) throws IOException {
        long started = System.nanoTime();
        long startMicros = tracer == null ? 0 : tracer.clock().micros();
        String requestId = ex.getRequestHeaders().getFirst("X-Request-Id");
        if (requestId == null || !requestId.matches("[A-Za-z0-9._-]{1,64}")) {
            requestId = String.format("req-%06d", REQUEST_IDS.incrementAndGet());
        }
        REQUEST_ID.set(requestId);
        String method = ex.getRequestMethod();
        // Matched while still encoded, then each segment is decoded once: decoding first would turn
        // %2F into a separator and decode %2525 twice.
        String path = ex.getRequestURI().getRawPath();
        Map<String, String> query = query(ex.getRequestURI().getRawQuery());
        String body;
        try (InputStream in = ex.getRequestBody()) {
            body = new String(in.readNBytes(64 * 1024), StandardCharsets.UTF_8);
        }
        Route route = null;
        Map<String, String> params = new LinkedHashMap<>();
        boolean pathKnown = false;
        for (Route r : routes) {
            Map<String, String> p = match(r, path);
            if (p != null) {
                pathKnown = true;
                if (r.method().equals(method)) {
                    route = r;
                    params = p;
                    break;
                }
            }
        }
        String routeLabel = route == null ? "unmatched" : route.pattern();
        Request request = new Request(method, path, routeLabel, params, query, body,
                name -> ex.getRequestHeaders().getFirst(name));
        TraceContext parent = TraceContext.parse(ex.getRequestHeaders().getFirst("traceparent"));
        TraceContext mine = tracer == null ? null
                : new TraceContext(parent == null ? tracer.newTraceId() : parent.traceId(), tracer.newSpanId());
        Response response;
        try {
            Route chosen = route;
            boolean known = pathKnown;
            response = tracer == null ? dispatch(chosen, known, request)
                    : tracer.with(mine, () -> dispatch(chosen, known, request));
        } finally {
            REQUEST_ID.remove();
        }
        ex.getResponseHeaders().set("X-Request-Id", requestId);
        if (mine != null) {
            ex.getResponseHeaders().set("traceparent", mine.header());
        }
        response.headers().forEach((k, v) -> ex.getResponseHeaders().set(k, v));
        byte[] bytes;
        if (response.body() instanceof String s) {
            ex.getResponseHeaders().set("Content-Type", "text/plain; version=0.0.4; charset=utf-8");
            bytes = s.getBytes(StandardCharsets.UTF_8);
        } else {
            ex.getResponseHeaders().set("Content-Type", "application/json");
            bytes = Json.write(response.body()).getBytes(StandardCharsets.UTF_8);
        }
        long micros = (System.nanoTime() - started) / 1_000;
        observe(request, response.status(), micros, requestId, mine, parent, startMicros);
        try (ex) {
            ex.sendResponseHeaders(response.status(), bytes.length == 0 ? -1 : bytes.length);
            if (bytes.length > 0) {
                try (OutputStream out = ex.getResponseBody()) {
                    out.write(bytes);
                }
            }
        } catch (IOException clientGone) {
            // The caller timed out and closed the connection: nothing to send to.
        }
    }

    private Response dispatch(Route route, boolean pathKnown, Request request) {
        if (!request.path().equals("/health") && !request.path().equals("/metrics")) {
            if (faults.down()) {
                return Response.of(503, error(service + " is down"));
            }
            if (faults.takeFail()) {
                return Response.of(503, error(service + ": injected failure"));
            }
            if (faults.delayMs > 0) {
                try {
                    Thread.sleep(faults.delayMs);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        }
        if (route == null) {
            return pathKnown ? Response.of(405, error("method not allowed"))
                    : Response.of(404, error("unknown route " + request.path()));
        }
        Response r;
        try {
            r = route.handler().handle(request);
        } catch (IllegalArgumentException e) {
            r = Response.of(400, error(e.getMessage()));
        } catch (NoSuchElementException e) {
            r = Response.of(404, error(e.getMessage()));
        } catch (IllegalStateException e) {
            r = Response.of(409, error(e.getMessage()));
        } catch (DependencyException e) {
            int status = e.kind() == DependencyException.Kind.TIMEOUT ? 504
                    : e.kind() == DependencyException.Kind.REJECTED ? 502 : 503;
            Map<String, String> h = status == 503 ? Map.of("Retry-After", "1") : Map.of();
            r = new Response(status, error(e.getMessage()), h);
        } catch (Exception e) {
            r = Response.of(500, error("internal error: " + e));
        }
        if (!request.path().equals("/health") && faults.takeDrop()) {
            return Response.of(503, error(service + ": response lost (injected)"));
        }
        return r;
    }

    /**
     * An error body.
     *
     * @param message the message
     * @return {@code {"error": message}}
     */
    public static Map<String, Object> error(String message) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("error", message == null ? "error" : message);
        return m;
    }

    private void observe(Request request, int status, long micros, String requestId, TraceContext mine,
                         TraceContext parent, long startMicros) {
        String label = extraLabel;
        String[] labels = label == null
                ? new String[] {"service", service, "route", request.route()}
                : new String[] {"service", service, label, extraLabelValue.apply(request), "route", request.route()};
        metrics.histogram("http_request_latency_seconds", "HTTP request latency by process and route", labels)
                .record(micros);
        String[] withStatus = java.util.Arrays.copyOf(labels, labels.length + 2);
        withStatus[labels.length] = "status";
        withStatus[labels.length + 1] = Integer.toString(status);
        metrics.counter("http_requests_total", "HTTP requests by process, route and status", withStatus).inc();
        if (mine != null && !request.path().equals("/metrics") && !request.path().equals("/health")) {
            tracer.record(new Span(mine.traceId(), mine.spanId(), parent == null ? null : parent.spanId(), service,
                    "server", request.method() + " " + request.route(), startMicros, micros, status));
        }
        Map<String, Object> line = new LinkedHashMap<>();
        line.put("ts", Instant.now().toString());
        line.put("level", status >= 500 ? "ERROR" : status >= 400 ? "WARN" : "INFO");
        line.put("msg", "request");
        line.put("service", service);
        line.put("requestId", requestId);
        if (mine != null) {
            line.put("traceId", mine.traceId());
            line.put("spanId", mine.spanId());
        }
        line.put("method", request.method());
        line.put("path", request.path());
        if (label != null) {
            line.put(label, extraLabelValue.apply(request));
        }
        line.put("status", status);
        line.put("latencyMs", micros / 1000.0);
        log.accept(Json.write(line));
    }

    private static Map<String, String> match(Route r, String path) {
        // Without the look-behind a path of many slashes takes quadratic time: 60,000 of them, 20 s per route.
        String[] got = path.replaceAll("(?<!/)/+$", "").split("/");
        String[] want = r.parts();
        if (path.equals("/") && r.pattern().equals("/")) {
            return new LinkedHashMap<>();
        }
        if (got.length != want.length) {
            return null;
        }
        Map<String, String> params = new LinkedHashMap<>();
        for (int i = 0; i < want.length; i++) {
            if (want[i].startsWith("{") && want[i].endsWith("}")) {
                if (got[i].isEmpty()) {
                    return null;
                }
                // in a path, unlike in a query, "+" is a plain character
                params.put(want[i].substring(1, want[i].length() - 1),
                        URLDecoder.decode(got[i].replace("+", "%2B"), StandardCharsets.UTF_8));
            } else if (!want[i].equals(got[i])) {
                return null;
            }
        }
        return params;
    }

    private static Map<String, String> query(String raw) {
        Map<String, String> q = new LinkedHashMap<>();
        if (raw == null || raw.isEmpty()) {
            return q;
        }
        for (String pair : raw.split("&")) {
            int eq = pair.indexOf('=');
            String k = URLDecoder.decode(eq < 0 ? pair : pair.substring(0, eq), StandardCharsets.UTF_8);
            String v = eq < 0 ? "" : URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8);
            q.putIfAbsent(k, v);
        }
        return q;
    }
}
