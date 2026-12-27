package com.tutorials.outbox.http;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.tutorials.outbox.OutboxService;
import com.tutorials.outbox.metrics.Metrics;
import com.tutorials.outbox.order.BackPressureException;
import com.tutorials.outbox.order.Order;
import com.tutorials.outbox.order.OrderResult;
import com.tutorials.outbox.store.ConflictException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * HTTP API of the order service and its outbox.
 *
 * <ul>
 *   <li>{@code POST /orders} {@code {"orderId":"o-1","customerId":"c-1","amountCents":1250}}
 *       -> 201 (200 with {@code "replayed":true} for an identical repeat)</li>
 *   <li>{@code GET /orders/{id}} - the order (read-your-writes)</li>
 *   <li>{@code POST /orders/{id}/status} {@code {"status":"PAID"}} -> 200, new version and event</li>
 *   <li>{@code GET /outbox/stats} - pending rows per partition, oldest pending age, relays and
 *       their partitions, broker duplicates, consumer counters, database load</li>
 *   <li>{@code POST /admin/pump} - run one round of relays and consumer now</li>
 *   <li>{@code POST /admin/broker} {@code {"down":true}} - take the broker down or bring it back</li>
 *   <li>{@code POST /admin/relays/{id}/crash}, {@code POST /admin/relays/{id}/restart}</li>
 *   <li>{@code GET /health}, {@code GET /metrics} (Prometheus text format)</li>
 * </ul>
 * Every response carries {@code X-Request-Id} (the caller's or a new one) and every request
 * is logged as one JSON line with that id. Status codes: 400 bad input, 404 unknown order or
 * route, 409 a different order with the same id, a forbidden status change or a write that
 * kept racing, 503 with {@code Retry-After} while back-pressure refuses writes.
 *
 * @author Animesh Kumar Dubey
 */
public final class OutboxHttpServer {

    static {
        // The JDK server sends headers and body in two writes; with Nagle's algorithm on,
        // the second waits for the client's delayed ACK (about 40 ms per request).
        if (System.getProperty("sun.net.httpserver.nodelay") == null) {
            System.setProperty("sun.net.httpserver.nodelay", "true");
        }
        // Off by default in the JDK: eight clients that announce a body and never send it would
        // hold every request thread for as long as they stay connected. With this limit the server
        // closes a connection whose request has not arrived completely after 10 seconds.
        if (System.getProperty("sun.net.httpserver.maxReqTime") == null) {
            System.setProperty("sun.net.httpserver.maxReqTime", "10");
        }
    }

    private final HttpServer server;
    private final ExecutorService executor;
    private final OutboxService service;
    private final Metrics metrics;
    private final Consumer<String> log;
    private final AtomicLong requestIds = new AtomicLong();

    /**
     * Per-request state. HttpExchange attributes are NOT per request on JDK 21 (they live in
     * the shared HttpContext), so the start time and id live in a ThreadLocal: each request
     * runs start to finish on one executor thread.
     */
    private static final class RequestState {
        final long started = System.nanoTime();
        String requestId;
        Integer status;
    }

    private final ThreadLocal<RequestState> current = new ThreadLocal<>();

    /**
     * Creates and binds (but does not start) the server.
     *
     * @param port    TCP port on 127.0.0.1; 0 picks a free one
     * @param service the wired service
     * @param metrics the registry the service also writes to
     * @param log     receives one structured JSON line per request
     * @throws IOException if the port cannot be bound
     */
    public OutboxHttpServer(int port, OutboxService service, Metrics metrics, Consumer<String> log)
            throws IOException {
        this.service = service;
        this.metrics = metrics;
        this.log = log;
        this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        this.executor = Executors.newFixedThreadPool(8);
        server.setExecutor(executor);
        server.createContext("/", this::route);
    }

    /** Starts accepting requests. */
    public void start() {
        server.start();
    }

    /** Stops the server and its threads (not the service's pump). */
    public void stop() {
        server.stop(0);
        executor.shutdownNow();
    }

    /** @return the bound port */
    public int port() {
        return server.getAddress().getPort();
    }

    private void route(HttpExchange exchange) throws IOException {
        RequestState state = new RequestState();
        current.set(state);
        String requestId = exchange.getRequestHeaders().getFirst("X-Request-Id");
        if (requestId == null || !requestId.matches("[A-Za-z0-9._-]{1,64}")) {
            requestId = String.format("req-%06d", requestIds.incrementAndGet());
        }
        state.requestId = requestId;
        exchange.getResponseHeaders().set("X-Request-Id", requestId);
        try (exchange) {
            handle(exchange, exchange.getRequestMethod(), exchange.getRequestURI().getPath());
        } catch (RuntimeException unexpected) {
            if (state.status == null) {
                send(exchange, 500, error("internal error: " + unexpected));
            }
        } finally {
            current.remove();
        }
    }

    /** write, read or admin: the label of the latency histogram. */
    static String operation(String method, String path) {
        if (method.equals("POST") && path.startsWith("/orders")) {
            return "write";
        }
        if (method.equals("GET") && (path.startsWith("/orders") || path.startsWith("/outbox"))) {
            return "read";
        }
        return "admin";
    }

    private void observe(HttpExchange exchange, int status, String orderResult) {
        RequestState state = current.get();
        state.status = status;
        long micros = (System.nanoTime() - state.started) / 1000;
        String method = exchange.getRequestMethod();
        String path = exchange.getRequestURI().getPath();
        String op = operation(method, path);
        metrics.histogram("outbox_request_latency_seconds", "HTTP request latency by operation", "op", op)
                .record(micros);
        if (orderResult != null) {
            metrics.counter("outbox_orders_total", "Order writes by result", "result", orderResult).inc();
        }
        Map<String, Object> line = new LinkedHashMap<>();
        line.put("ts", Instant.now().toString());
        line.put("level", status >= 500 ? "ERROR" : status >= 400 ? "WARN" : "INFO");
        line.put("msg", "request");
        line.put("requestId", state.requestId);
        line.put("method", method);
        line.put("path", path);
        line.put("op", op);
        line.put("status", status);
        line.put("latencyMs", micros / 1000.0);
        log.accept(Json.write(line));
    }

    private void handle(HttpExchange ex, String method, String path) throws IOException {
        // (?<!/): try each run of slashes once. Plain "/+$" starts again at every slash of a run,
        // so a path of 60,000 slashes would keep this thread busy for many seconds.
        String[] p = path.replaceAll("(?<!/)/+$", "").split("/");
        if (p.length < 2) {
            send(ex, 404, error("unknown route"));
            return;
        }
        try {
            switch (p[1]) {
                case "health" -> send(ex, 200, Map.of("status", "ok"));
                case "metrics" -> sendText(ex, 200, metrics.scrape());
                case "orders" -> orders(ex, method, p);
                case "outbox" -> {
                    if (p.length == 3 && p[2].equals("stats") && method.equals("GET")) {
                        send(ex, 200, service.stats());
                    } else {
                        send(ex, 404, error("unknown route"));
                    }
                }
                case "admin" -> admin(ex, method, p);
                default -> send(ex, 404, error("unknown route"));
            }
        } catch (NoSuchElementException e) {
            send(ex, 404, error(e.getMessage()));
        } catch (IllegalArgumentException e) {
            send(ex, 400, error(e.getMessage()));
        }
    }

    private void orders(HttpExchange ex, String method, String[] p) throws IOException {
        if (p.length == 2 && method.equals("POST")) {
            Map<String, Object> body = body(ex);
            String orderId = string(body, "orderId");
            // The id becomes one segment of /orders/{id}: a slash or a dot-dot could be stored but
            // never asked for again.
            if (!orderId.matches("[A-Za-z0-9][A-Za-z0-9._-]*")) {
                throw new IllegalArgumentException("orderId may hold only letters, digits, '.', '_' and '-', "
                        + "and starts with a letter or digit");
            }
            String customerId = string(body, "customerId");
            Object amount = body.get("amountCents");
            if (!(amount instanceof Long cents)) {
                throw new IllegalArgumentException("amountCents must be a whole number");
            }
            try {
                OrderResult r = service.orders().create(orderId, customerId, cents);
                Map<String, Object> out = view(r);
                countAndSend(ex, r.replayed() ? 200 : 201, out, r.replayed() ? "replayed" : "created");
            } catch (BackPressureException e) {
                ex.getResponseHeaders().set("Retry-After", "1");
                countAndSend(ex, 503, error(e.getMessage()), "refused");
            } catch (IllegalStateException e) {
                countAndSend(ex, 409, error(e.getMessage()), "conflict");
            }
            return;
        }
        if (p.length == 3 && method.equals("GET")) {
            Order o = service.orders().get(p[2]);
            if (o == null) {
                send(ex, 404, error("no order " + p[2]));
            } else {
                send(ex, 200, order(o));
            }
            return;
        }
        if (p.length == 4 && p[3].equals("status") && method.equals("POST")) {
            String status = string(body(ex), "status");
            try {
                countAndSend(ex, 200, view(service.orders().changeStatus(p[2], status)), "updated");
            } catch (BackPressureException e) {
                ex.getResponseHeaders().set("Retry-After", "1");
                countAndSend(ex, 503, error(e.getMessage()), "refused");
            } catch (IllegalStateException | ConflictException e) {
                countAndSend(ex, 409, error(e.getMessage()), "conflict");
            }
            return;
        }
        send(ex, 404, error("unknown route"));
    }

    private void admin(HttpExchange ex, String method, String[] p) throws IOException {
        if (!method.equals("POST")) {
            send(ex, 404, error("unknown route"));
            return;
        }
        if (p.length == 3 && p[2].equals("pump")) {
            send(ex, 200, service.pump());
        } else if (p.length == 3 && p[2].equals("broker")) {
            Object down = body(ex).get("down");
            if (!(down instanceof Boolean d)) {
                throw new IllegalArgumentException("down must be true or false");
            }
            service.broker().setDown(d);
            send(ex, 200, Map.of("down", d));
        } else if (p.length == 5 && p[2].equals("relays") && p[4].equals("crash")) {
            service.crashRelay(p[3]);
            send(ex, 200, Map.of("relay", p[3], "crashed", true));
        } else if (p.length == 5 && p[2].equals("relays") && p[4].equals("restart")) {
            service.restartRelay(p[3]);
            send(ex, 200, Map.of("relay", p[3], "crashed", false));
        } else {
            send(ex, 404, error("unknown route"));
        }
    }

    private static Map<String, Object> view(OrderResult r) {
        Map<String, Object> out = order(r.order());
        out.put("replayed", r.replayed());
        if (r.event() != null) {
            out.put("eventId", r.event().eventId());
            out.put("eventType", r.event().type());
            out.put("partition", r.event().partition());
        }
        return out;
    }

    private static Map<String, Object> order(Order o) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("orderId", o.orderId());
        out.put("customerId", o.customerId());
        out.put("amountCents", o.amountCents());
        out.put("status", o.status());
        out.put("version", o.version());
        return out;
    }

    private static String string(Map<String, Object> body, String field) {
        if (!(body.get(field) instanceof String s) || s.isBlank()) {
            throw new IllegalArgumentException(field + " is required");
        }
        if (s.length() > 128) {
            throw new IllegalArgumentException(field + " is longer than 128 characters");
        }
        return s;
    }

    private static Map<String, Object> body(HttpExchange ex) throws IOException {
        try (InputStream in = ex.getRequestBody()) {
            byte[] bytes = in.readNBytes(64 * 1024 + 1);
            if (bytes.length > 64 * 1024) {
                throw new IllegalArgumentException("body larger than 64 KiB");
            }
            return Json.parseObject(new String(bytes, StandardCharsets.UTF_8));
        }
    }

    private static Map<String, Object> error(String message) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("error", message);
        return m;
    }

    private void countAndSend(HttpExchange ex, int status, Object body, String result) throws IOException {
        write(ex, status, "application/json", Json.write(body), result);
    }

    private void send(HttpExchange ex, int status, Object body) throws IOException {
        write(ex, status, "application/json", Json.write(body), null);
    }

    private void sendText(HttpExchange ex, int status, String text) throws IOException {
        write(ex, status, "text/plain; version=0.0.4; charset=utf-8", text, null);
    }

    private void write(HttpExchange ex, int status, String type, String body, String orderResult) throws IOException {
        // Metrics and the log line first, so a client that scrapes /metrics right after its
        // own request always sees that request counted.
        observe(ex, status, orderResult);
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", type);
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(bytes);
        }
    }
}
