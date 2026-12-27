package com.tutorials.saga.http;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.tutorials.saga.bus.OrderDetails;
import com.tutorials.saga.core.Mode;
import com.tutorials.saga.orchestration.SagaRecord;
import com.tutorials.saga.order.OrderService;
import com.tutorials.saga.system.RealTimeDriver;
import com.tutorials.saga.system.SagaSystem;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * HTTP API of the saga system (real time, the clock is a {@link RealTimeDriver}).
 *
 * <ul>
 *   <li>{@code GET /health}</li>
 *   <li>{@code POST /orders} {@code {"orderId":"o-1","sku":"sku-1","qty":1,"amountMinor":2500,
 *       "card":"tok_ok","address":"1 Main St","mode":"orchestration","wait":true}} starts a saga
 *       (idempotent by order id); with {@code wait} (the default) it answers when the saga
 *       ends or after {@code waitMs} (default 5000): 201 ended, 202 still running, 200 the
 *       same order again (header {@code Idempotent-Replayed: true}), 422 the same order id
 *       with different details. At most 12 requests wait at a time: one more is answered at
 *       once, so waiting clients never hold every request thread</li>
 *   <li>{@code GET /orders/{orderId}}, {@code POST /orders/{orderId}/cancel}</li>
 *   <li>{@code GET /sagas/{sagaId}}: state, owner, fencing token, effects in every service,
 *       consistency, history</li>
 *   <li>{@code GET /instances}, {@code POST /instances/{id}/crash}, {@code POST /instances/{id}/restart}</li>
 *   <li>{@code GET /inventory}, {@code POST /faults} {@code {"drop":0.01,"duplicate":0.02,
 *       "paymentTransient":0.1,...}}, {@code GET /consistency}</li>
 *   <li>{@code GET /metrics}: Prometheus text</li>
 * </ul>
 *
 * <p>Every response carries {@code X-Request-Id} (the caller's when it is safe, otherwise a
 * new {@code req-000001}); every request writes one JSON log line with it and, for saga
 * routes, the saga id, which is the correlation id of the saga's own log lines.
 *
 * @author Animesh Kumar Dubey
 */
public final class SagaHttpServer {

    /** Header carrying the request id. */
    public static final String REQUEST_ID = "X-Request-Id";

    // Per-request state lives in locals and this ThreadLocal, never in HttpExchange
    // attributes: those are shared by the whole context on JDK 21.
    private static final ThreadLocal<Integer> STATUS = new ThreadLocal<>();
    private static final ThreadLocal<String> SAGA = new ThreadLocal<>();

    private static final int THREADS = 16;
    /** Requests that may wait for their saga at a time; the other threads stay free for quick answers. */
    private static final int MAX_WAITING = 12;
    /** Longest time a request may wait for its saga. */
    private static final long MAX_WAIT_MS = 30_000;
    /** Largest request body read into memory. */
    private static final int MAX_BODY_BYTES = 64 * 1024;
    /** A request, body included, must have arrived within this time or its connection is closed. */
    private static final int MAX_REQUEST_SECONDS = 10;
    /** The only route labels in the metrics; anything a client makes up counts as "other". */
    private static final Set<String> ROUTES = Set.of("GET /health", "POST /orders", "GET /orders/{id}",
            "POST /orders/{id}/cancel", "GET /sagas/{id}", "GET /instances", "POST /instances/{id}/crash",
            "POST /instances/{id}/restart", "GET /inventory", "GET /consistency", "POST /faults", "GET /metrics");

    /** A request body over the limit: answered 413. */
    private static final class BodyTooLarge extends RuntimeException {
        private static final long serialVersionUID = 1L;
    }

    private final HttpServer server;
    private final ExecutorService executor;
    private final SagaSystem system;
    private final RealTimeDriver driver;
    private final com.tutorials.saga.metrics.Metrics metrics;
    private final Consumer<String> log;
    private final AtomicLong requestIds = new AtomicLong();
    private final Semaphore waiting = new Semaphore(MAX_WAITING);

    /**
     * Creates and binds (but does not start) the server.
     *
     * @param port    TCP port on 127.0.0.1; 0 picks a free one
     * @param system  the saga system (already started, scheduler at 0)
     * @param driver  its real-time driver
     * @param metrics registry served on {@code /metrics} (saga metrics already registered)
     * @param log     receives one JSON line per request
     * @throws IOException if the port cannot be bound
     */
    public SagaHttpServer(int port, SagaSystem system, RealTimeDriver driver,
                          com.tutorials.saga.metrics.Metrics metrics, Consumer<String> log) throws IOException {
        System.setProperty("sun.net.httpserver.nodelay", "true"); // no 40 ms Nagle delay on keep-alive
        // Off by default in the JDK: sixteen clients that announce a body and never send it would
        // hold every request thread for as long as they stay connected.
        if (System.getProperty("sun.net.httpserver.maxReqTime") == null) {
            System.setProperty("sun.net.httpserver.maxReqTime", Integer.toString(MAX_REQUEST_SECONDS));
        }
        this.system = system;
        this.driver = driver;
        this.metrics = metrics;
        this.log = log;
        this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        this.executor = Executors.newFixedThreadPool(THREADS);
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
        SAGA.remove();
        // (?<!/): try each run of slashes once. Plain "/+$" starts again at every slash of a run,
        // so a path of 60,000 slashes would keep this thread busy for many seconds.
        String[] p = ex.getRequestURI().getPath().replaceAll("(?<!/)/+$", "").split("/");
        String route = routeLabel(ex.getRequestMethod(), p);
        try {
            dispatch(ex, ex.getRequestMethod(), p, requestId);
        } finally {
            int status = STATUS.get();
            String sagaId = SAGA.get();
            STATUS.remove();
            SAGA.remove();
            long micros = (System.nanoTime() - started) / 1000;
            metrics.counter("saga_http_requests_total", "HTTP requests by route and status", "route", route,
                    "status", Integer.toString(status)).inc();
            metrics.histogram("saga_http_request_seconds", "HTTP request latency by route", "route", route)
                    .record(micros);
            Map<String, Object> line = new LinkedHashMap<>();
            line.put("ts", Instant.now().toString());
            line.put("level", status >= 500 ? "ERROR" : status >= 400 ? "WARN" : "INFO");
            line.put("msg", "request");
            line.put("requestId", requestId);
            if (sagaId != null) {
                line.put("sagaId", sagaId);
            }
            line.put("method", ex.getRequestMethod());
            line.put("path", ex.getRequestURI().getPath());
            line.put("route", route);
            line.put("status", status);
            line.put("latencyMs", micros / 1000.0);
            log.accept(Json.write(line));
        }
    }

    private String requestId(HttpExchange ex) {
        String given = ex.getRequestHeaders().getFirst(REQUEST_ID);
        if (given != null && given.matches("[A-Za-z0-9._-]{1,64}")) {
            return given;
        }
        return String.format("req-%06d", requestIds.incrementAndGet());
    }

    /**
     * @param method HTTP method
     * @param p      path split on "/"
     * @return the matched route with ids replaced by {id}, or "other" for anything unknown: every
     *         label costs memory for as long as the server runs, so clients must not invent them
     */
    static String routeLabel(String method, String[] p) {
        StringBuilder b = new StringBuilder(method).append(' ');
        for (int i = 1; i < p.length; i++) {
            boolean id = i == 2 && (p[1].equals("orders") || p[1].equals("sagas") || p[1].equals("instances"));
            b.append('/').append(id ? "{id}" : p[i]);
        }
        String label = b.toString();
        return ROUTES.contains(label) ? label : "other";
    }

    private void dispatch(HttpExchange ex, String method, String[] p, String requestId) throws IOException {
        try (ex) {
            try {
                String head = p.length < 2 ? "" : p[1];
                switch (head) {
                    case "health" -> send(ex, 200, Map.of("status", "ok"));
                    case "orders" -> orders(ex, method, p);
                    case "sagas" -> sagas(ex, method, p);
                    case "instances" -> instances(ex, method, p);
                    case "inventory" -> requireGet(ex, method, () -> system.inventory().stockReport());
                    case "consistency" -> requireGet(ex, method, () -> Views.consistency(system.check()));
                    case "faults" -> faults(ex, method);
                    case "metrics" -> metricsEndpoint(ex, method);
                    default -> send(ex, 404, error("unknown route"));
                }
            } catch (NoSuchElementException e) {
                send(ex, 404, error(e.getMessage()));
            } catch (IllegalArgumentException e) {
                send(ex, 400, error(e.getMessage()));
            } catch (IllegalStateException e) {
                send(ex, 409, error(e.getMessage()));
            } catch (BodyTooLarge e) {
                send(ex, 413, error("body over " + MAX_BODY_BYTES + " bytes"));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                send(ex, 503, error("interrupted"));
            } catch (RuntimeException e) {
                // A bug in this server: say so to the client, and give the cause only to the log.
                Map<String, Object> line = new LinkedHashMap<>();
                line.put("ts", Instant.now().toString());
                line.put("level", "ERROR");
                line.put("msg", "unexpected exception");
                line.put("requestId", requestId);
                line.put("error", e.toString());
                log.accept(Json.write(line));
                send(ex, 500, error("internal error"));
            }
        }
    }

    private interface Body {
        Object get();
    }

    private void requireGet(HttpExchange ex, String method, Body body) throws IOException {
        if (!method.equals("GET")) {
            send(ex, 405, error("use GET"));
            return;
        }
        Object v;
        synchronized (system) {
            advance();
            v = body.get();
        }
        send(ex, 200, v);
    }

    /** Runs everything due before acting, so the handler sees the present. Caller holds the monitor. */
    private void advance() {
        system.scheduler().runUntil(driver.nowMicros());
    }

    private void orders(HttpExchange ex, String method, String[] p) throws IOException, InterruptedException {
        if (p.length == 2 && method.equals("POST")) {
            createOrder(ex);
        } else if (p.length == 3 && method.equals("GET")) {
            Map<String, Object> v;
            synchronized (system) {
                advance();
                OrderService.Order o = system.orders().get(p[2]);
                if (o == null) {
                    throw new NoSuchElementException("no order " + p[2]);
                }
                SAGA.set(o.sagaId());
                v = new LinkedHashMap<>();
                v.put("orderId", p[2]);
                v.put("sagaId", o.sagaId());
                v.put("status", o.status().name());
                v.put("cancelRequested", o.cancelRequested());
                v.put("reason", o.reason());
            }
            send(ex, 200, v);
        } else if (p.length == 4 && p[3].equals("cancel") && method.equals("POST")) {
            SagaSystem.CancelResult result;
            synchronized (system) {
                advance();
                result = system.cancel(p[2]);
                SAGA.set(system.orders().get(p[2]).sagaId());
                system.notifyAll();
            }
            int status = switch (result) {
                case WILL_CANCEL_BEFORE_PAYMENT, CANCELLED_AT_ONCE -> 202;
                default -> 409;
            };
            send(ex, status, Map.of("orderId", p[2], "result", result.name()));
        } else {
            send(ex, 404, error("unknown route"));
        }
    }

    private void createOrder(HttpExchange ex) throws IOException, InterruptedException {
        Map<String, Object> body = Json.parseObject(rawBody(ex));
        String given = optString(body, "orderId");
        // A random id: a counter (o-1, o-2, ...) would run into ids that clients chose, and this
        // new order would be taken for a retry of somebody else's.
        String orderId = given != null ? given : "o-" + UUID.randomUUID();
        if (!orderId.matches("[A-Za-z0-9._-]{1,64}")) {
            throw new IllegalArgumentException("orderId: 1-64 letters, digits, '.', '_' or '-'");
        }
        OrderDetails details = new OrderDetails(orderId, requireString(body, "sku"), quantity(body),
                longField(body, "amountMinor", -1), optString(body, "card"), optString(body, "address"));
        String modeName = optString(body, "mode");
        Mode mode = modeName == null ? Mode.ORCHESTRATION : Mode.parse(modeName);
        boolean wait = optBoolean(body, "wait", true);
        long waitMs = Math.clamp(longField(body, "waitMs", 5_000), 0, MAX_WAIT_MS);
        String sagaId;
        boolean replay;
        synchronized (system) {
            advance();
            OrderService.Order existing = system.orders().get(orderId);
            replay = existing != null;
            if (replay && (!existing.details().equals(details) || existing.mode() != mode)) {
                SAGA.set(existing.sagaId());
                send(ex, 422, error("order " + orderId + " exists with different details"));
                return;
            }
            sagaId = system.startSaga(mode, details).sagaId;
            SAGA.set(sagaId);
            system.notifyAll();
            if (wait && waiting.tryAcquire()) {
                try {
                    long deadline = System.nanoTime() + waitMs * 1_000_000;
                    while (!system.saga(sagaId).state.terminal()) {
                        long left = (deadline - System.nanoTime()) / 1_000_000;
                        if (left <= 0) {
                            break;
                        }
                        system.wait(left);
                    }
                } finally {
                    waiting.release();
                }
            }
        }
        Map<String, Object> view;
        boolean ended;
        synchronized (system) {
            SagaRecord r = system.saga(sagaId);
            ended = r.state.terminal();
            view = Views.saga(system, r);
        }
        if (replay) {
            ex.getResponseHeaders().set("Idempotent-Replayed", "true");
        }
        send(ex, replay ? 200 : ended ? 201 : 202, view);
    }

    private void sagas(HttpExchange ex, String method, String[] p) throws IOException {
        if (p.length != 3 || !method.equals("GET")) {
            send(ex, 404, error("unknown route"));
            return;
        }
        SAGA.set(p[2]);
        Map<String, Object> v;
        synchronized (system) {
            advance();
            SagaRecord r = system.saga(p[2]);
            if (r == null) {
                throw new NoSuchElementException("no saga " + p[2]);
            }
            v = Views.saga(system, r);
        }
        send(ex, 200, v);
    }

    private void instances(HttpExchange ex, String method, String[] p) throws IOException {
        if (p.length == 2 && method.equals("GET")) {
            requireGet(ex, method, () -> {
                Map<String, Object> v = new LinkedHashMap<>();
                v.put("instances", Views.instances(system));
                v.put("ownership", system.cluster().ownership());
                return v;
            });
        } else if (p.length == 4 && method.equals("POST") && (p[3].equals("crash") || p[3].equals("restart"))) {
            Object v;
            synchronized (system) {
                advance();
                system.cluster().instance(p[2]);
                if (p[3].equals("crash")) {
                    if (system.cluster().instance(p[2]).crashed()) {
                        throw new IllegalStateException(p[2] + " is already down");
                    }
                    v = Map.of("instance", p[2], "partitionsAbandoned", system.cluster().crash(p[2]));
                } else {
                    system.cluster().restart(p[2]);
                    v = Map.of("instance", p[2], "session", system.cluster().instance(p[2]).session());
                }
                system.notifyAll();
            }
            send(ex, 200, v);
        } else {
            send(ex, 404, error("unknown route"));
        }
    }

    private void faults(HttpExchange ex, String method) throws IOException {
        if (!method.equals("POST")) {
            send(ex, 405, error("use POST"));
            return;
        }
        Map<String, Object> body = Json.parseObject(rawBody(ex));
        Map<String, Object> now = new LinkedHashMap<>();
        synchronized (system) {
            var c = system.config();
            // Check every field before changing any: a refused request changes nothing.
            double drop = rate(body, "drop", c.drop);
            double duplicate = rate(body, "duplicate", c.duplicate);
            double inventory = rate(body, "inventoryTransient", c.inventoryTransient);
            double payment = rate(body, "paymentTransient", c.paymentTransient);
            double shipping = rate(body, "shippingTransient", c.shippingTransient);
            c.drop = drop;
            c.duplicate = duplicate;
            c.inventoryTransient = inventory;
            c.paymentTransient = payment;
            c.shippingTransient = shipping;
            now.put("drop", c.drop);
            now.put("duplicate", c.duplicate);
            now.put("inventoryTransient", c.inventoryTransient);
            now.put("paymentTransient", c.paymentTransient);
            now.put("shippingTransient", c.shippingTransient);
        }
        send(ex, 200, now);
    }

    private static double rate(Map<String, Object> body, String field, double current) {
        Object v = body.get(field);
        if (v == null) {
            return current;
        }
        if (!(v instanceof Number n) || n.doubleValue() < 0 || n.doubleValue() > 1) {
            throw new IllegalArgumentException(field + " must be a number between 0 and 1");
        }
        return n.doubleValue();
    }

    private void metricsEndpoint(HttpExchange ex, String method) throws IOException {
        if (!method.equals("GET")) {
            send(ex, 405, error("use GET"));
            return;
        }
        synchronized (system) {
            advance();
        }
        byte[] bytes = metrics.scrape().getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "text/plain; version=0.0.4; charset=utf-8");
        STATUS.set(200);
        ex.sendResponseHeaders(200, bytes.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(bytes);
        }
    }

    private static String rawBody(HttpExchange ex) throws IOException {
        try (InputStream in = ex.getRequestBody()) {
            byte[] bytes = in.readNBytes(MAX_BODY_BYTES + 1);
            if (bytes.length > MAX_BODY_BYTES) {
                throw new BodyTooLarge();
            }
            return new String(bytes, StandardCharsets.UTF_8);
        }
    }

    private static int quantity(Map<String, Object> body) {
        long qty = longField(body, "qty", 1);
        if (qty < 1 || qty > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("qty must be between 1 and " + Integer.MAX_VALUE);
        }
        return (int) qty;
    }

    private static boolean optBoolean(Map<String, Object> body, String field, boolean dflt) {
        Object v = body.get(field);
        if (v == null) {
            return dflt;
        }
        if (v instanceof Boolean b) {
            return b;
        }
        throw new IllegalArgumentException(field + " must be true or false");
    }

    private static String requireString(Map<String, Object> body, String field) {
        if (body.get(field) instanceof String value && !value.isBlank()) {
            return value;
        }
        throw new IllegalArgumentException(field + " is required");
    }

    private static String optString(Map<String, Object> body, String field) {
        Object v = body.get(field);
        if (v == null) {
            return null;
        }
        if (v instanceof String s && !s.isBlank()) {
            return s;
        }
        throw new IllegalArgumentException(field + " must be a non-empty string");
    }

    private static long longField(Map<String, Object> body, String field, long dflt) {
        Object v = body.get(field);
        if (v == null) {
            if (dflt < 0) {
                throw new IllegalArgumentException(field + " is required");
            }
            return dflt;
        }
        if (v instanceof Long l) {
            return l;
        }
        throw new IllegalArgumentException(field + " must be a whole number");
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
