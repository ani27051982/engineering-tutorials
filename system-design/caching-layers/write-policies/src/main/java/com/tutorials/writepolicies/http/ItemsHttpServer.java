package com.tutorials.writepolicies.http;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.tutorials.writepolicies.WritePoliciesService;
import com.tutorials.writepolicies.db.DbException;
import com.tutorials.writepolicies.metrics.Metrics;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * HTTP API of the cache write-policy service.
 *
 * <ul>
 *   <li>{@code GET /items/{id}?policy=cache-aside} -> 200
 *       {@code {"id","value","version","source","policy","node","latencyMs"}}, 404 for an item never
 *       written, 503 when the read failed (database down and nothing cached)</li>
 *   <li>{@code PUT /items/{id}?policy=write-back} {@code {"value":"blue"}} -> 200
 *       {@code {"id","version","source","policy","node","latencyMs"}}, 503 with {@code Retry-After}
 *       when back-pressure refuses it or the write failed</li>
 *   <li>{@code GET /policies}, {@code GET /stats?policy=...} (ring, nodes, dirty records,
 *       database counters, stale reads)</li>
 *   <li>{@code POST /admin/nodes/{id}/crash|detect|restart?policy=...},
 *       {@code POST /admin/db?policy=...} {@code {"down":true,"failureRate":0.1}},
 *       {@code POST /admin/flush?policy=...}: 503 with {@code Retry-After} when the database
 *       refuses the rows (nothing is lost, call again), 409 for detect on a node that answers</li>
 *   <li>{@code GET /health}, {@code GET /metrics} (Prometheus text format)</li>
 * </ul>
 * The policy defaults to {@code cache-aside}; {@code write-around} and {@code write-behind}
 * are accepted as aliases of {@code read-through} and {@code write-back}. Every response
 * carries {@code X-Request-Id} (the caller's or a new one) and every request is logged as
 * one JSON line with that id.
 *
 * @author Animesh Kumar Dubey
 */
public final class ItemsHttpServer {

    static {
        // The JDK server sends headers and body in two writes; with Nagle's algorithm on,
        // the second waits for the client's delayed ACK (about 40 ms per request).
        if (System.getProperty("sun.net.httpserver.nodelay") == null) {
            System.setProperty("sun.net.httpserver.nodelay", "true");
        }
        // Off by default in the JDK: sixteen clients that announce a body and never send it would
        // hold every request thread for as long as they stay connected. With this limit the server
        // closes a connection whose request has not arrived completely after 10 seconds.
        if (System.getProperty("sun.net.httpserver.maxReqTime") == null) {
            System.setProperty("sun.net.httpserver.maxReqTime", "10");
        }
    }

    private final HttpServer server;
    private final ExecutorService executor;
    private final WritePoliciesService service;
    private final Metrics metrics;
    private final Consumer<String> log;
    private final AtomicLong requestIds = new AtomicLong();

    /**
     * Per-request state. HttpExchange attributes are NOT per request on JDK 21 (they live in
     * the shared HttpContext), so the start time, id, policy and result live in a
     * ThreadLocal: each request runs start to finish on one executor thread.
     */
    private static final class RequestState {
        final long started = System.nanoTime();
        String requestId;
        Integer status;
        String policy;
        String op = "admin";
        String result;
        String source;
        Long modelledMicros;
        String error;
    }

    private final ThreadLocal<RequestState> current = new ThreadLocal<>();

    /**
     * Creates and binds (but does not start) the server.
     *
     * @param port    TCP port on 127.0.0.1; 0 picks a free one
     * @param service the service
     * @param metrics the registry the service's gauges are in
     * @param log     receives one structured JSON line per request
     * @throws IOException if the port cannot be bound
     */
    public ItemsHttpServer(int port, WritePoliciesService service, Metrics metrics, Consumer<String> log)
            throws IOException {
        this.service = service;
        this.metrics = metrics;
        this.log = log;
        this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        this.executor = Executors.newFixedThreadPool(16);
        server.setExecutor(executor);
        server.createContext("/", this::route);
    }

    /** Starts accepting requests. */
    public void start() {
        server.start();
    }

    /** Stops the server and its threads (not the service). */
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
            // Caught inside the try block: once it ends the exchange is closed, and a client
            // would get no answer at all.
            try {
                handle(exchange, exchange.getRequestMethod(), exchange.getRequestURI().getPath(),
                        query(exchange.getRequestURI().getRawQuery()));
            } catch (RuntimeException unexpected) {
                if (state.status == null) {
                    state.error = unexpected.toString();
                    send(exchange, 500, error("internal error"));
                }
            }
        } finally {
            current.remove();
        }
    }

    private void observe(HttpExchange exchange, int status) {
        RequestState state = current.get();
        state.status = status;
        long micros = (System.nanoTime() - state.started) / 1000;
        String policy = state.policy == null ? "none" : state.policy;
        metrics.histogram("cache_request_latency_seconds", "HTTP request latency by policy and operation",
                "policy", policy, "op", state.op).record(micros);
        if (state.result != null) {
            metrics.counter("cache_requests_total", "Item requests by policy, operation and result",
                    "policy", policy, "op", state.op, "result", state.result).inc();
        }
        if (state.source != null) {
            metrics.counter("cache_served_total", "Successful item requests by where they were served or stored",
                    "policy", policy, "op", state.op, "source", state.source).inc();
        }
        Map<String, Object> line = new LinkedHashMap<>();
        line.put("ts", Instant.now().toString());
        line.put("level", status >= 500 ? "ERROR" : status >= 400 ? "WARN" : "INFO");
        line.put("msg", "request");
        line.put("requestId", state.requestId);
        line.put("method", exchange.getRequestMethod());
        line.put("path", exchange.getRequestURI().getPath());
        line.put("policy", policy);
        line.put("op", state.op);
        line.put("status", status);
        if (state.source != null) {
            line.put("source", state.source);
        }
        if (state.modelledMicros != null) {
            line.put("modelledMs", state.modelledMicros / 1000.0);
        }
        line.put("latencyMs", micros / 1000.0);
        if (state.error != null) {
            line.put("error", state.error);
        }
        log.accept(Json.write(line));
    }

    private void handle(HttpExchange ex, String method, String path, Map<String, String> q) throws IOException {
        // The look-behind keeps this linear: "/+$" alone retries from every slash of a long run.
        String[] p = path.replaceAll("(?<!/)/+$", "").split("/");
        if (p.length < 2) {
            send(ex, 404, error("unknown route"));
            return;
        }
        try {
            switch (p[1]) {
                case "health" -> send(ex, 200, Map.of("status", "ok"));
                case "metrics" -> sendText(ex, 200, metrics.scrape());
                case "policies" -> send(ex, 200, Map.of("policies", service.policies()));
                case "stats" -> {
                    current.get().policy = policyLabel(q);
                    send(ex, 200, service.stats(q.get("policy")));
                }
                case "items" -> items(ex, method, p, q);
                case "admin" -> admin(ex, method, p, q);
                default -> send(ex, 404, error("unknown route"));
            }
        } catch (NoSuchElementException e) {
            send(ex, 404, error(e.getMessage()));
        } catch (IllegalArgumentException e) {
            send(ex, 400, error(e.getMessage()));
        } catch (DbException e) {
            // An admin call that needs the database (flush, detect, restart). Nothing was lost.
            ex.getResponseHeaders().set("Retry-After", "1");
            send(ex, 503, error(e.getMessage()));
        }
    }

    private static String policyLabel(Map<String, String> q) {
        String id = q.getOrDefault("policy", "cache-aside");
        return com.tutorials.writepolicies.policy.Policy.parse(id).id();
    }

    private void items(HttpExchange ex, String method, String[] p, Map<String, String> q) throws IOException {
        if (p.length != 3) {
            send(ex, 404, error("unknown route"));
            return;
        }
        String id = p[2];
        if (!id.matches("[A-Za-z0-9._:-]{1,128}")) {
            throw new IllegalArgumentException("item id must be 1 to 128 letters, digits or . _ : -");
        }
        RequestState state = current.get();
        state.policy = policyLabel(q);
        if (method.equals("GET")) {
            state.op = "read";
            WritePoliciesService.Result r = service.read(q.get("policy"), id);
            state.modelledMicros = r.micros();
            if (!r.ok()) {
                state.result = "error";
                ex.getResponseHeaders().set("Retry-After", "1");
                send(ex, 503, error(r.error()));
            } else if (r.value() == null) {
                state.result = "not_found";
                send(ex, 404, error("no item " + id));
            } else {
                state.result = r.stale() ? "stale" : "ok";
                state.source = r.source();
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("id", id);
                out.put("value", r.value());
                out.put("version", r.version());
                out.put("source", r.source());
                out.put("policy", r.policy());
                out.put("node", r.node());
                out.put("latencyMs", r.micros() / 1000.0);
                send(ex, 200, out);
            }
        } else if (method.equals("PUT")) {
            state.op = "write";
            Object value = body(ex).get("value");
            if (!(value instanceof String s) || s.length() > 1024) {
                throw new IllegalArgumentException("value must be a string of at most 1024 characters");
            }
            WritePoliciesService.Result r = service.write(q.get("policy"), id, s);
            state.modelledMicros = r.micros();
            if (!r.ok()) {
                state.result = r.refused() ? "refused" : "error";
                ex.getResponseHeaders().set("Retry-After", "1");
                send(ex, 503, error(r.error()));
            } else {
                state.result = "ok";
                state.source = r.source();
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("id", id);
                out.put("version", r.version());
                out.put("source", r.source());
                out.put("policy", r.policy());
                out.put("node", r.node());
                out.put("latencyMs", r.micros() / 1000.0);
                send(ex, 200, out);
            }
        } else {
            send(ex, 405, error("use GET or PUT"));
        }
    }

    private void admin(HttpExchange ex, String method, String[] p, Map<String, String> q) throws IOException {
        if (!method.equals("POST")) {
            send(ex, 404, error("unknown route"));
            return;
        }
        current.get().policy = policyLabel(q);
        String policy = q.get("policy");
        if (p.length == 5 && p[2].equals("nodes")) {
            switch (p[4]) {
                case "crash" -> send(ex, 200, service.crash(policy, p[3]));
                case "detect" -> {
                    try {
                        send(ex, 200, service.detect(policy, p[3]));
                    } catch (IllegalStateException alive) {
                        send(ex, 409, error(alive.getMessage()));
                    }
                }
                case "restart" -> send(ex, 200, service.restart(policy, p[3]));
                default -> send(ex, 404, error("unknown route"));
            }
        } else if (p.length == 3 && p[2].equals("db")) {
            Map<String, Object> body = body(ex);
            Boolean down = null;
            Double rate = null;
            if (body.containsKey("down")) {
                if (!(body.get("down") instanceof Boolean d)) {
                    throw new IllegalArgumentException("down must be true or false");
                }
                down = d;
            }
            if (body.containsKey("failureRate")) {
                if (!(body.get("failureRate") instanceof Number n)) {
                    throw new IllegalArgumentException("failureRate must be a number");
                }
                rate = n.doubleValue();
            }
            send(ex, 200, service.database(policy, down, rate));
        } else if (p.length == 3 && p[2].equals("flush")) {
            send(ex, 200, service.flush(policy));
        } else {
            send(ex, 404, error("unknown route"));
        }
    }

    static Map<String, String> query(String raw) {
        Map<String, String> out = new HashMap<>();
        if (raw == null || raw.isEmpty()) {
            return out;
        }
        for (String pair : raw.split("&")) {
            int eq = pair.indexOf('=');
            String k = eq < 0 ? pair : pair.substring(0, eq);
            String v = eq < 0 ? "" : pair.substring(eq + 1);
            out.put(URLDecoder.decode(k, StandardCharsets.UTF_8), URLDecoder.decode(v, StandardCharsets.UTF_8));
        }
        return out;
    }

    private static Map<String, Object> body(HttpExchange ex) throws IOException {
        try (InputStream in = ex.getRequestBody()) {
            byte[] bytes = in.readNBytes(64 * 1024 + 1);
            if (bytes.length > 64 * 1024) {
                throw new IllegalArgumentException("body larger than 64 KiB");
            }
            String text = new String(bytes, StandardCharsets.UTF_8);
            return text.isBlank() ? Map.of() : Json.parseObject(text);
        }
    }

    private static Map<String, Object> error(String message) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("error", message == null ? "failed" : message);
        return m;
    }

    private void send(HttpExchange ex, int status, Object body) throws IOException {
        write(ex, status, "application/json", Json.write(body));
    }

    private void sendText(HttpExchange ex, int status, String text) throws IOException {
        write(ex, status, "text/plain; version=0.0.4; charset=utf-8", text);
    }

    private void write(HttpExchange ex, int status, String type, String body) throws IOException {
        // Metrics and the log line first, so a client that scrapes /metrics right after its
        // own request always sees that request counted.
        observe(ex, status);
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", type);
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(bytes);
        }
    }
}
