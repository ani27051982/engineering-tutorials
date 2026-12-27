package com.tutorials.indexing.http;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.tutorials.indexing.IndexingService;
import com.tutorials.indexing.metrics.Metrics;
import com.tutorials.indexing.planner.Query;
import com.tutorials.indexing.table.IndexDef;
import com.tutorials.indexing.table.Schema;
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

/**
 * HTTP API of the indexing service.
 *
 * <ul>
 *   <li>{@code POST /orders} {@code {"userId":42,"status":"pending"}} -> 201 the row, index entries
 *       written and pages touched; {@code GET /orders/{id}}, {@code DELETE /orders/{id}}</li>
 *   <li>{@code GET /query?userId=42&createdAt=lo..hi&select=id,amount&limit=20} -> the plan the
 *       planner chose (EXPLAIN-like JSON with the rejected plans and their costs), the measured
 *       pages and rows; {@code GET /explain?...} plans without running</li>
 *   <li>{@code GET /indexes}, {@code GET /indexes/{name}},
 *       {@code POST /indexes} {@code {"name","columns":[..],"include":[..],"where":{"status":"pending"},
 *       "mode":"online"|"blocking"}}, {@code POST /indexes/{name}/rebuild},
 *       {@code DELETE /indexes/{name}}, {@code POST /analyze}, {@code GET /stats}</li>
 *   <li>{@code POST /sharded/orders} {@code {"userId":7,"amount":1999}},
 *       {@code GET /sharded/orders?userId=7&index=local|global|global-sync&covering=true}</li>
 *   <li>{@code GET /health}, {@code GET /metrics} (Prometheus text format)</li>
 * </ul>
 * Every response carries {@code X-Request-Id} (the caller's or a new one) and every request is
 * logged as one JSON line with that id.
 *
 * @author Animesh Kumar Dubey
 */
public final class IndexingHttpServer {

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
    private final IndexingService service;
    private final Metrics metrics;
    private final Consumer<String> log;
    private final AtomicLong requestIds = new AtomicLong();

    /**
     * Per-request state. HttpExchange attributes are NOT per request on JDK 21 (they live in the
     * shared HttpContext), so the start time, id, route and plan live in a ThreadLocal: each
     * request runs start to finish on one executor thread.
     */
    private static final class RequestState {
        final long started = System.nanoTime();
        String requestId;
        Integer status;
        String route = "unknown";
        String plan;
        String failure;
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
    public IndexingHttpServer(int port, IndexingService service, Metrics metrics, Consumer<String> log)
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
            // The inner try answers before try-with-resources closes the exchange: a catch on the
            // outer try would run after the close, and the client would get no answer at all.
            try {
                handle(exchange, exchange.getRequestMethod(), exchange.getRequestURI().getPath(),
                        query(exchange.getRequestURI().getRawQuery()));
            } catch (RuntimeException unexpected) {
                if (state.status == null) {
                    state.failure = unexpected.toString();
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
        metrics.histogram("indexing_http_request_latency_seconds", "HTTP request latency by route",
                "route", state.route).record(micros);
        metrics.counter("indexing_http_requests_total", "HTTP requests by route and status class",
                "route", state.route, "code", (status / 100) + "xx").inc();
        Map<String, Object> line = new LinkedHashMap<>();
        line.put("ts", Instant.now().toString());
        line.put("level", status >= 500 ? "ERROR" : status >= 400 ? "WARN" : "INFO");
        line.put("msg", "request");
        line.put("requestId", state.requestId);
        line.put("method", exchange.getRequestMethod());
        line.put("path", exchange.getRequestURI().getPath());
        line.put("route", state.route);
        line.put("status", status);
        if (state.plan != null) {
            line.put("plan", state.plan);
        }
        if (state.failure != null) {
            line.put("error", state.failure); // the cause goes to the log, not to the client
        }
        line.put("latencyMs", micros / 1000.0);
        log.accept(Json.write(line));
    }

    private void handle(HttpExchange ex, String method, String path, Map<String, String> q) throws IOException {
        // The look-behind keeps this linear: "/+$" alone retries from every slash of a long run.
        String[] p = path.replaceAll("(?<!/)/+$", "").split("/");
        if (p.length < 2) {
            send(ex, 404, error("unknown route"));
            return;
        }
        RequestState state = current.get();
        try {
            switch (p[1]) {
                case "health" -> {
                    state.route = "health";
                    requireGet(method, p);
                    send(ex, 200, Map.of("status", "ok"));
                }
                case "metrics" -> {
                    state.route = "metrics";
                    requireGet(method, p);
                    sendText(ex, 200, metrics.scrape());
                }
                case "stats" -> {
                    state.route = "stats";
                    requireGet(method, p);
                    send(ex, 200, service.stats());
                }
                case "orders" -> orders(ex, method, p);
                case "query", "explain" -> query(ex, method, p, q);
                case "analyze" -> {
                    state.route = "analyze";
                    requireNoSubPath(p);
                    requirePost(method);
                    send(ex, 200, service.analyze());
                }
                case "indexes" -> indexes(ex, method, p);
                case "sharded" -> sharded(ex, method, p, q);
                default -> send(ex, 404, error("unknown route"));
            }
        } catch (NoSuchElementException e) {
            send(ex, 404, error(e.getMessage()));
        } catch (MethodNotAllowed e) {
            send(ex, 405, error(e.getMessage()));
        } catch (IllegalStateException e) {
            ex.getResponseHeaders().set("Retry-After", "1");
            send(ex, 503, error(e.getMessage()));
        } catch (IllegalArgumentException e) {
            send(ex, e.getMessage() != null && e.getMessage().contains("already exists") ? 409 : 400,
                    error(e.getMessage()));
        }
    }

    private static final class MethodNotAllowed extends RuntimeException {
        private static final long serialVersionUID = 1L;

        MethodNotAllowed(String message) {
            super(message);
        }
    }

    private static void requirePost(String method) {
        if (!method.equals("POST")) {
            throw new MethodNotAllowed("use POST");
        }
    }

    private static void requireGet(String method, String[] p) {
        requireNoSubPath(p);
        if (!method.equals("GET")) {
            throw new MethodNotAllowed("use GET");
        }
    }

    private static void requireNoSubPath(String[] p) {
        if (p.length > 2) {
            throw new NoSuchElementException("unknown route");
        }
    }

    private void orders(HttpExchange ex, String method, String[] p) throws IOException {
        RequestState state = current.get();
        if (p.length == 2) {
            state.route = "orders_insert";
            requirePost(method);
            send(ex, 201, service.insert(body(ex)));
            return;
        }
        if (p.length != 3) {
            send(ex, 404, error("unknown route"));
            return;
        }
        long id = parseId(p[2]);
        switch (method) {
            case "GET" -> {
                state.route = "orders_get";
                send(ex, 200, service.get(id));
            }
            case "DELETE" -> {
                state.route = "orders_delete";
                send(ex, 200, service.delete(id));
            }
            default -> throw new MethodNotAllowed("use GET or DELETE");
        }
    }

    private static long parseId(String s) {
        try {
            return Long.parseLong(s);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("id must be a whole number");
        }
    }

    private void query(HttpExchange ex, String method, String[] p, Map<String, String> q) throws IOException {
        RequestState state = current.get();
        state.route = p[1];
        requireGet(method, p);
        Query query = IndexingService.parse(q);
        Double rpc = null;
        if (q.containsKey("randomPageCost")) {
            try {
                rpc = Double.parseDouble(q.get("randomPageCost"));
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("randomPageCost must be a number");
            }
        }
        Map<String, Object> out;
        if (p[1].equals("explain")) {
            out = service.explain(query, rpc);
        } else {
            int limit = 20;
            if (q.containsKey("limit")) {
                try {
                    limit = Integer.parseInt(q.get("limit"));
                } catch (NumberFormatException e) {
                    throw new IllegalArgumentException("limit must be a whole number");
                }
            }
            out = service.query(query, limit, rpc);
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> plan = (Map<String, Object>) out.get("plan");
        state.plan = plan.get("plan") + (plan.containsKey("index") ? "(" + plan.get("index") + ")" : "");
        send(ex, 200, out);
    }

    private void indexes(HttpExchange ex, String method, String[] p) throws IOException {
        RequestState state = current.get();
        if (p.length == 2) {
            if (method.equals("GET")) {
                state.route = "indexes_list";
                send(ex, 200, Map.of("indexes", service.indexes()));
                return;
            }
            state.route = "indexes_create";
            requirePost(method);
            Map<String, Object> body = body(ex);
            Object mode = body.getOrDefault("mode", "online");
            if (!"online".equals(mode) && !"blocking".equals(mode)) { // mode is null for {"mode":null}
                throw new IllegalArgumentException("mode must be online or blocking");
            }
            IndexDef def = definition(body);
            Map<String, Object> out = service.createIndex(def, mode.equals("online"));
            send(ex, "building".equals(out.get("state")) ? 202 : 201, out);
            return;
        }
        String name = p[2];
        if (p.length == 3) {
            switch (method) {
                case "GET" -> {
                    state.route = "indexes_get";
                    send(ex, 200, service.index(name));
                }
                case "DELETE" -> {
                    state.route = "indexes_drop";
                    service.dropIndex(name);
                    send(ex, 200, Map.of("dropped", name));
                }
                default -> throw new MethodNotAllowed("use GET or DELETE");
            }
            return;
        }
        if (p.length == 4 && p[3].equals("rebuild")) {
            state.route = "indexes_rebuild";
            requirePost(method);
            send(ex, 200, service.rebuild(name));
            return;
        }
        send(ex, 404, error("unknown route"));
    }

    private static IndexDef definition(Map<String, Object> body) {
        if (!(body.get("name") instanceof String name)) {
            throw new IllegalArgumentException("name is required");
        }
        List<String> columns = strings(body.get("columns"), "columns");
        List<String> include = body.containsKey("include") ? strings(body.get("include"), "include") : List.of();
        String partialColumn = null;
        long partialValue = 0;
        if (body.get("where") instanceof Map<?, ?> where) {
            if (where.size() != 1) {
                throw new IllegalArgumentException("where takes one column, e.g. {\"status\":\"pending\"}");
            }
            Map.Entry<?, ?> e = where.entrySet().iterator().next();
            partialColumn = String.valueOf(e.getKey());
            if (!Schema.COLUMNS.contains(partialColumn)) {
                throw new IllegalArgumentException("unknown partial-index column " + partialColumn);
            }
            partialValue = IndexingService.value(partialColumn, e.getValue());
        } else if (body.containsKey("where")) {
            throw new IllegalArgumentException("where must be an object");
        }
        return new IndexDef(name, columns, include, partialColumn, partialValue, false);
    }

    private static List<String> strings(Object v, String field) {
        if (!(v instanceof List<?> list) || list.isEmpty()) {
            throw new IllegalArgumentException(field + " must be a non-empty list of column names");
        }
        List<String> out = new ArrayList<>();
        for (Object o : list) {
            if (!(o instanceof String s)) {
                throw new IllegalArgumentException(field + " must be a list of column names");
            }
            out.add(s);
        }
        return out;
    }

    private void sharded(HttpExchange ex, String method, String[] p, Map<String, String> q) throws IOException {
        RequestState state = current.get();
        if (p.length != 3 || !p[2].equals("orders")) {
            send(ex, 404, error("unknown route"));
            return;
        }
        if (method.equals("POST")) {
            state.route = "sharded_insert";
            Map<String, Object> body = body(ex);
            send(ex, 201, service.shardedInsert(IndexingService.value("userId", body.get("userId")),
                    body.containsKey("amount") ? IndexingService.value("amount", body.get("amount")) : 1000));
            return;
        }
        if (!method.equals("GET")) {
            throw new MethodNotAllowed("use GET or POST");
        }
        state.route = "sharded_query";
        if (!q.containsKey("userId")) {
            throw new IllegalArgumentException("userId is required");
        }
        long user = IndexingService.value("userId", q.get("userId"));
        send(ex, 200, service.shardedQuery(user, q.getOrDefault("index", "local"),
                Boolean.parseBoolean(q.getOrDefault("covering", "false"))));
    }

    static Map<String, String> query(String raw) {
        Map<String, String> out = new LinkedHashMap<>();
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
