// Author: Animesh Kumar Dubey
package com.tutorials.pool.http;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.tutorials.pool.app.Outcome;
import com.tutorials.pool.metrics.Metrics;
import com.tutorials.pool.routing.ShardRouter;
import com.tutorials.pool.system.PoolSystem;
import com.tutorials.pool.system.RealTimeDriver;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/**
 * HTTP API of the pooled service (real time; 32 handler threads and the {@link RealTimeDriver}
 * take turns under one lock).
 *
 * <ul>
 *   <li>{@code GET /health}</li>
 *   <li>{@code POST /orders} {@code {"user":"u-1","item":"book"}}: writes on the user's shard
 *       primary; 201 with the shard, the LSN and the acquire wait; 503 with
 *       {@code Retry-After: 1} when no connection was free in time</li>
 *   <li>{@code GET /orders/{user}?read=ryw|replica|primary}: the user's rows; default
 *       {@code ryw} (read-your-writes: the replica if it has caught up with the user's last
 *       write, else the primary); the answer says which server served it and whether it was
 *       stale</li>
 *   <li>{@code GET /reports}: a slow report through the small reports pool</li>
 *   <li>{@code GET /pools}: every pool's counters</li>
 *   <li>{@code POST /admin/failover} {@code {"shard":0,"downMs":300}}</li>
 *   <li>{@code POST /admin/leak} {@code {"holdMs":3000}}: borrows a reports connection and
 *       holds it past the leak threshold (2 s), to show the warning</li>
 *   <li>{@code GET /metrics}: Prometheus text</li>
 * </ul>
 *
 * <p>Every response carries {@code X-Request-Id} (the caller's when it is safe and does not look
 * like one of ours, otherwise a new {@code req-000001}); every request writes one JSON log line
 * with it, and the pools' own warnings carry the same id.
 *
 * @author Animesh Kumar Dubey
 */
public final class PoolHttpServer {

    /** Header carrying the request id. */
    public static final String REQUEST_ID = "X-Request-Id";

    // Per-request state lives in locals and these ThreadLocals, never in HttpExchange
    // attributes: those are shared by the whole context on JDK 21.
    private static final ThreadLocal<Integer> STATUS = new ThreadLocal<>();
    private static final ThreadLocal<Map<String, Object>> EXTRA = ThreadLocal.withInitial(LinkedHashMap::new);

    private static final long WAIT_MS = 5_000;

    /** Longest a client may take to send a request: slow bodies must not hold the handler threads. */
    private static final int MAX_REQUEST_SECONDS = 10;

    /** The route labels. Fixed, because every label is a metric series that is never dropped. */
    private static final Set<String> ROUTES = Set.of("GET /health", "GET /metrics", "GET /pools", "GET /reports",
            "POST /orders", "GET /orders/{user}", "POST /admin/failover", "POST /admin/leak");
    private static final String OTHER = "other";

    private final HttpServer server;
    private final ExecutorService executor;
    private final PoolSystem system;
    private final RealTimeDriver driver;
    private final Metrics metrics;
    private final Consumer<String> log;
    private final AtomicLong requestIds = new AtomicLong();

    /**
     * Creates and binds (but does not start) the server.
     *
     * @param port    TCP port on 127.0.0.1; 0 picks a free one
     * @param system  the pooled service (scheduler at 0)
     * @param driver  its real-time driver
     * @param metrics registry served on {@code /metrics} (pool metrics already registered)
     * @param log     receives one JSON line per request
     * @throws IOException if the port cannot be bound
     */
    public PoolHttpServer(int port, PoolSystem system, RealTimeDriver driver, Metrics metrics,
                          Consumer<String> log) throws IOException {
        System.setProperty("sun.net.httpserver.nodelay", "true"); // no 40 ms Nagle delay on keep-alive
        if (System.getProperty("sun.net.httpserver.maxReqTime") == null) { // off by default in the JDK
            System.setProperty("sun.net.httpserver.maxReqTime", Integer.toString(MAX_REQUEST_SECONDS));
        }
        this.system = system;
        this.driver = driver;
        this.metrics = metrics;
        this.log = log;
        this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        this.executor = Executors.newFixedThreadPool(32);
        server.setExecutor(executor);
        server.createContext("/", this::route);
    }

    /** Starts accepting requests. */
    public void start() {
        server.start();
    }

    /** Stops the server and its threads (not the driver). */
    public void stop() {
        server.stop(0);
        executor.shutdownNow();
    }

    /** @return the bound port */
    public int port() {
        return server.getAddress().getPort();
    }

    private void route(HttpExchange ex) throws IOException {
        long started = System.nanoTime();
        String requestId = requestId(ex);
        ex.getResponseHeaders().set(REQUEST_ID, requestId);
        STATUS.set(500);
        EXTRA.get().clear();
        String[] p = ex.getRequestURI().getPath().split("/"); // drops empty parts at the end, in linear time
        String route = routeLabel(ex.getRequestMethod(), p);
        try {
            dispatch(ex, ex.getRequestMethod(), p, requestId);
        } finally {
            int status = STATUS.get();
            Map<String, Object> extra = new LinkedHashMap<>(EXTRA.get());
            STATUS.remove();
            EXTRA.remove();
            long micros = (System.nanoTime() - started) / 1000;
            metrics.counter("http_requests_total", "HTTP requests by route and status", "route", route, "status",
                    Integer.toString(status)).inc();
            metrics.histogram("http_request_seconds", "HTTP request latency by route", "route", route)
                    .record(micros);
            Map<String, Object> line = new LinkedHashMap<>();
            line.put("ts", Instant.now().toString());
            line.put("level", status >= 500 ? "ERROR" : status >= 400 ? "WARN" : "INFO");
            line.put("msg", "request");
            line.put("requestId", requestId);
            line.put("method", ex.getRequestMethod());
            line.put("path", ex.getRequestURI().getPath());
            line.put("route", route);
            line.put("status", status);
            line.put("latencyMs", micros / 1000.0);
            line.putAll(extra);
            log.accept(Json.write(line));
        }
    }

    private String requestId(HttpExchange ex) {
        String given = ex.getRequestHeaders().getFirst(REQUEST_ID);
        if (given != null && given.matches("[A-Za-z0-9._-]{1,64}") && !given.matches("req-\\d{6,}")) {
            return given;
        }
        return String.format("req-%06d", requestIds.incrementAndGet());
    }

    /**
     * @param method HTTP method
     * @param p      path split on "/"
     * @return the route, user ids replaced by {user}; {@code other} for everything that is not a
     *         route, so that a scan of random paths cannot fill the memory with metric series
     */
    static String routeLabel(String method, String[] p) {
        boolean oneUser = p.length == 3 && p[1].equals("orders");
        String label = method + " " + (oneUser ? "/orders/{user}" : String.join("/", p));
        return ROUTES.contains(label) ? label : OTHER;
    }

    private void dispatch(HttpExchange ex, String method, String[] p, String requestId) throws IOException {
        try (ex) {
            try {
                String path = String.join("/", p);
                switch (path) {
                    case "/health" -> send(ex, 200, Map.of("status", "ok"));
                    case "/metrics" -> metricsEndpoint(ex, method);
                    case "/pools" -> {
                        requireMethod(method, "GET");
                        Object v;
                        synchronized (system) {
                            advance();
                            v = system.poolViews();
                        }
                        send(ex, 200, v);
                    }
                    case "/reports" -> {
                        requireMethod(method, "GET");
                        Outcome o = await(done -> system.report(requestId, done));
                        answer(ex, o, 200, Map.of());
                    }
                    case "/admin/failover", "/admin/leak" -> admin(ex, method, path, requestId);
                    default -> {
                        if (p.length > 1 && p[1].equals("orders")) {
                            orders(ex, method, p, requestId);
                        } else {
                            send(ex, 404, error("unknown route"));
                        }
                    }
                }
            } catch (MethodException e) {
                send(ex, 405, error(e.getMessage()));
            } catch (IllegalArgumentException e) {
                send(ex, 400, error(e.getMessage()));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                send(ex, 503, error("interrupted"));
            } catch (RuntimeException e) { // our bug, not the client's: answer all the same
                EXTRA.get().put("exception", e + " at " + (e.getStackTrace().length > 0 ? e.getStackTrace()[0] : "?"));
                send(ex, 500, error("internal error"));
            }
        }
    }

    private static final class MethodException extends RuntimeException {
        MethodException(String m) {
            super(m);
        }
    }

    private static void requireMethod(String method, String expected) {
        if (!method.equals(expected)) {
            throw new MethodException("use " + expected);
        }
    }

    /** Runs everything due before acting, so the handler sees the present. Caller holds the monitor. */
    private void advance() {
        system.scheduler().runUntil(driver.nowMicros());
    }

    /**
     * Starts an asynchronous operation under the lock and waits for its callback.
     *
     * @param start starts the operation with a callback
     * @param <T>   result type
     * @return the result, or null if it did not finish within 5 s
     */
    @SuppressWarnings("unchecked")
    private <T> T await(Consumer<Consumer<T>> start) throws InterruptedException {
        Object[] box = new Object[1];
        boolean[] done = new boolean[1];
        synchronized (system) {
            advance();
            start.accept(v -> {
                box[0] = v;
                done[0] = true;
            });
            system.notifyAll();
            long deadline = System.nanoTime() + WAIT_MS * 1_000_000;
            while (!done[0]) {
                long left = (deadline - System.nanoTime()) / 1_000_000;
                if (left <= 0) {
                    return null;
                }
                system.wait(left);
            }
        }
        return (T) box[0];
    }

    private void orders(HttpExchange ex, String method, String[] p, String requestId)
            throws IOException, InterruptedException {
        if (p.length == 2) {
            requireMethod(method, "POST");
            Map<String, Object> body = Json.parseObject(rawBody(ex));
            String user = id(body.get("user"), "user");
            String item = body.get("item") instanceof String s && !s.isBlank() && s.length() <= 200 ? s : null;
            if (item == null) {
                throw new IllegalArgumentException("item is required (1 to 200 characters)");
            }
            int shard;
            synchronized (system) {
                shard = system.router().shardFor(user).id();
            }
            EXTRA.get().put("user", user);
            EXTRA.get().put("shard", shard);
            Outcome o = await(done -> system.placeOrder(user, item, requestId, done));
            Map<String, Object> v = new LinkedHashMap<>();
            v.put("user", user);
            v.put("shard", shard);
            if (o != null && o.ok()) {
                v.put("lsn", o.result().lsn());
            }
            answer(ex, o, 201, v);
        } else if (p.length == 3) {
            requireMethod(method, "GET");
            String user = id(p[2], "user");
            ShardRouter.ReadMode mode = readMode(ex.getRequestURI().getRawQuery());
            EXTRA.get().put("user", user);
            ShardRouter.Read r = await(done -> system.orders(user, mode, requestId, done));
            Map<String, Object> v = new LinkedHashMap<>();
            v.put("user", user);
            v.put("read", mode.name());
            Outcome o = r == null ? null : r.outcome();
            if (r != null) {
                v.put("shard", r.shard());
                v.put("servedBy", r.role());
                v.put("stale", r.stale());
                EXTRA.get().put("servedBy", r.role());
                if (o.ok()) {
                    v.put("rows", o.result().value());
                }
            }
            answer(ex, o, 200, v);
        } else {
            send(ex, 404, error("unknown route"));
        }
    }

    private void admin(HttpExchange ex, String method, String path, String requestId)
            throws IOException, InterruptedException {
        requireMethod(method, "POST");
        Map<String, Object> body = Json.parseObject(rawBody(ex));
        if (path.equals("/admin/failover")) {
            int shard = (int) number(body, "shard", 0, 0, 63);
            long downMs = number(body, "downMs", 300, 0, 60_000);
            String name;
            synchronized (system) {
                advance();
                name = system.failover(shard, downMs * 1000);
                system.notifyAll();
            }
            send(ex, 200, Map.of("failedOver", name, "downMs", downMs));
        } else {
            long holdMs = number(body, "holdMs", 3_000, 0, 60_000);
            String origin = origin();
            Boolean ok = await(done -> system.leak(requestId, origin, holdMs * 1000, done));
            if (Boolean.TRUE.equals(ok)) {
                send(ex, 202, Map.of("pool", "reports", "holdMs", holdMs, "origin", origin));
            } else {
                ex.getResponseHeaders().set("Retry-After", "1");
                send(ex, 503, error("no reports connection free"));
            }
        }
    }

    /**
     * The borrowing call site, the way a pool with leak detection captures it: the first
     * frames of the caller's stack, cheapest with {@link StackWalker}.
     */
    private static String origin() {
        return StackWalker.getInstance().walk(frames -> frames.skip(1).limit(3)
                .map(f -> f.getClassName().substring(f.getClassName().lastIndexOf('.') + 1) + "."
                        + f.getMethodName() + "(" + f.getFileName() + ":" + f.getLineNumber() + ")")
                .collect(Collectors.joining(" <- ")));
    }

    private void answer(HttpExchange ex, Outcome o, int okStatus, Map<String, Object> view) throws IOException {
        Map<String, Object> v = new LinkedHashMap<>(view);
        if (o == null) {
            v.put("error", "no answer within " + WAIT_MS + " ms");
            send(ex, 504, v);
            return;
        }
        v.put("acquireWaitMs", o.waitMicros() / 1000.0);
        v.put("attempts", o.attempts());
        EXTRA.get().put("acquireWaitMs", o.waitMicros() / 1000.0);
        if (o.ok()) {
            send(ex, okStatus, v);
            return;
        }
        v.put("error", o.status().name());
        v.put("detail", o.detail());
        EXTRA.get().put("error", o.status().name());
        switch (o.status()) {
            case ACQUIRE_TIMEOUT, REJECTED, CONNECT_FAILED, BROKEN, QUERY_TIMEOUT -> {
                ex.getResponseHeaders().set("Retry-After", "1");
                send(ex, 503, v);
            }
            default -> send(ex, 500, v);
        }
    }

    private static ShardRouter.ReadMode readMode(String query) {
        String read = "ryw";
        if (query != null) {
            for (String kv : query.split("&")) {
                if (kv.startsWith("read=")) {
                    read = kv.substring(5);
                }
            }
        }
        return switch (read) {
            case "ryw" -> ShardRouter.ReadMode.READ_YOUR_WRITES;
            case "replica" -> ShardRouter.ReadMode.REPLICA;
            case "primary" -> ShardRouter.ReadMode.PRIMARY;
            default -> throw new IllegalArgumentException("read must be ryw, replica or primary");
        };
    }

    private static String id(Object v, String field) {
        if (v instanceof String s && s.matches("[A-Za-z0-9._-]{1,64}")) {
            return s;
        }
        throw new IllegalArgumentException(field + ": 1 to 64 letters, digits, '.', '_' or '-'");
    }

    private static long number(Map<String, Object> body, String field, long dflt, long min, long max) {
        Object v = body.get(field);
        if (v == null) {
            return dflt;
        }
        if (v instanceof Long l && l >= min && l <= max) {
            return l;
        }
        throw new IllegalArgumentException(field + " must be a whole number from " + min + " to " + max);
    }

    private void metricsEndpoint(HttpExchange ex, String method) throws IOException {
        requireMethod(method, "GET");
        String text;
        synchronized (system) { // lock order: system, then metrics (handlers never hold both the other way)
            advance();
            text = metrics.scrape();
        }
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "text/plain; version=0.0.4; charset=utf-8");
        STATUS.set(200);
        ex.sendResponseHeaders(200, bytes.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(bytes);
        }
    }

    private static String rawBody(HttpExchange ex) throws IOException {
        try (InputStream in = ex.getRequestBody()) {
            byte[] b = in.readNBytes(64 * 1024);
            String s = new String(b, StandardCharsets.UTF_8);
            return s.isBlank() ? "{}" : s;
        }
    }

    private static void send(HttpExchange exchange, int status, Object body) throws IOException {
        STATUS.set(status);
        byte[] bytes = Json.write(body).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private static Map<String, Object> error(String message) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", message);
        return body;
    }
}
