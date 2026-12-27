package com.tutorials.kafka.http;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.tutorials.kafka.broker.Acks;
import com.tutorials.kafka.metrics.Metrics;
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
 * The HTTP API of the in-process log broker (JDK {@code com.sun.net.httpserver}).
 *
 * <pre>
 * GET    /health
 * GET    /metrics                                   Prometheus text, lag included
 * GET    /topics
 * POST   /topics                                    {"name","partitions","replicationFactor","minInsyncReplicas"}
 * GET    /topics/{topic}                            leader, ISR, high watermark per partition
 * POST   /topics/{topic}/partitions                 {"total": 8}
 * POST   /topics/{topic}/produce                    {"acks":"all","records":[{"key","value"}]}
 * GET    /topics/{topic}/partitions/{p}/records?offset=0&amp;max=100
 * POST   /groups/{group}/members                    {"topics":["events"],"assignor","protocol"}
 * DELETE /groups/{group}/members/{member}
 * POST   /groups/{group}/members/{member}/poll      {"max": 100}
 * POST   /groups/{group}/members/{member}/commit    {} or {"offsets":{"events-0": 42}}
 * GET    /groups/{group}                            members, assignment, lag
 * GET    /brokers
 * POST   /brokers/{id}/crash | /brokers/{id}/restart
 * </pre>
 *
 * <p>Every response carries {@code X-Request-Id} (the caller's, if it sent a sane one) and
 * every request is logged as one JSON line with that id.
 *
 * @author Animesh Kumar Dubey
 */
public final class KafkaHttpServer {

    static {
        // Off by default in the JDK: sixteen clients that announce a body and never send it would
        // hold every request thread for as long as they stay connected. With this limit the server
        // closes a connection whose request has not arrived completely after 10 seconds.
        if (System.getProperty("sun.net.httpserver.maxReqTime") == null) {
            System.setProperty("sun.net.httpserver.maxReqTime", "10");
        }
    }

    /** Request id header. */
    public static final String REQUEST_ID = "X-Request-Id";

    // Per-request state lives in locals and this ThreadLocal, never in HttpExchange
    // attributes: those are shared by the whole context on JDK 21.
    private static final ThreadLocal<Integer> STATUS = new ThreadLocal<>();

    /** Largest request body: 10,000 records of 800 bytes each. More is answered with 413. */
    static final int MAX_BODY_BYTES = 8 * 1024 * 1024;

    /** Every route there is, as metric labels and log lines name it. */
    private static final List<String> ROUTES = List.of("GET /health", "GET /metrics", "GET /topics", "POST /topics",
            "GET /topics/{topic}", "POST /topics/{topic}/partitions", "POST /topics/{topic}/produce",
            "GET /topics/{topic}/partitions/{p}/records", "POST /groups/{group}/members",
            "DELETE /groups/{group}/members/{member}", "POST /groups/{group}/members/{member}/poll",
            "POST /groups/{group}/members/{member}/commit", "GET /groups/{group}", "GET /brokers",
            "POST /brokers/{id}/crash", "POST /brokers/{id}/restart");

    private final HttpServer server;
    private final ExecutorService executor;
    private final LogService service;
    private final Metrics metrics;
    private final Consumer<String> log;
    private final AtomicLong requestIds = new AtomicLong();

    /**
     * @param port    port (0 for any free port)
     * @param service the broker cluster
     * @param metrics metrics registry
     * @param log     where JSON log lines go
     * @throws IOException if the port cannot be bound
     */
    public KafkaHttpServer(int port, LogService service, Metrics metrics, Consumer<String> log) throws IOException {
        System.setProperty("sun.net.httpserver.nodelay", "true"); // no 40 ms Nagle delay on keep-alive
        this.service = service;
        this.metrics = metrics;
        this.log = log;
        this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        this.executor = Executors.newFixedThreadPool(16);
        server.setExecutor(executor);
        server.createContext("/", this::route);
    }

    /** Starts serving. */
    public void start() {
        server.start();
    }

    /** Stops serving. */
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
        String path = ex.getRequestURI().getPath();
        String[] p = path.split("/"); // drops empty parts at the end
        String route = routeLabel(ex.getRequestMethod(), p);
        String failure = null;
        try (ex) {
            try {
                dispatch(ex, ex.getRequestMethod(), p);
            } catch (RuntimeException e) { // a bug in here: the caller still gets an answer, the log the reason
                failure = e.toString();
                send(ex, 500, error("internal error"));
            }
        } finally {
            int status = STATUS.get();
            STATUS.remove();
            long micros = (System.nanoTime() - started) / 1000;
            metrics.counter("kafka_http_requests_total", "HTTP requests by route and status", "route", route,
                    "status", Integer.toString(status)).inc();
            metrics.histogram("kafka_http_request_seconds", "HTTP request latency by route", "route", route)
                    .record(micros);
            Map<String, Object> line = new LinkedHashMap<>();
            line.put("ts", Instant.now().toString());
            line.put("level", status >= 500 ? "ERROR" : status >= 400 ? "WARN" : "INFO");
            line.put("msg", "request");
            line.put("requestId", requestId);
            line.put("method", ex.getRequestMethod());
            line.put("path", path);
            line.put("route", route);
            line.put("status", status);
            line.put("latencyMs", micros / 1000.0);
            if (failure != null) {
                line.put("error", failure);
            }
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
     * @param p      path split on '/'
     * @return the matching entry of {@link #ROUTES}, or {@code other}: every label value costs a
     *         histogram, so a caller must not be able to make up new ones
     */
    static String routeLabel(String method, String[] p) {
        for (String route : ROUTES) {
            String[] want = route.split("[ /]+");
            boolean same = want[0].equals(method) && want.length == p.length;
            for (int i = 1; same && i < p.length; i++) {
                same = want[i].startsWith("{") || want[i].equals(p[i]);
            }
            if (same) {
                return route;
            }
        }
        return "other";
    }

    private void dispatch(HttpExchange ex, String method, String[] p) throws IOException {
        try {
            String head = p.length < 2 ? "" : p[1];
            if (p.length > 2 && (head.equals("health") || head.equals("metrics"))) {
                throw new NoSuchElementException("unknown route");
            }
            switch (head) {
                case "health" -> {
                    requireMethod(method, "GET");
                    send(ex, 200, Map.of("status", "ok"));
                }
                case "metrics" -> metricsEndpoint(ex, method);
                case "topics" -> topics(ex, method, p);
                case "groups" -> groups(ex, method, p);
                case "brokers" -> brokers(ex, method, p);
                default -> send(ex, 404, error("unknown route"));
            }
        } catch (NoSuchElementException e) {
            send(ex, 404, error(e.getMessage()));
        } catch (WrongMethod e) {
            send(ex, 405, error(e.getMessage()));
        } catch (BodyTooLarge e) {
            send(ex, 413, error(e.getMessage()));
        } catch (IllegalArgumentException e) {
            send(ex, 400, error(e.getMessage()));
        } catch (IllegalStateException e) {
            send(ex, 409, error(e.getMessage()));
        }
    }

    private void topics(HttpExchange ex, String method, String[] p) throws IOException {
        if (p.length == 2) {
            if (method.equals("GET")) {
                send(ex, 200, Map.of("topics", service.topics()));
            } else if (method.equals("POST")) {
                Map<String, Object> b = body(ex);
                send(ex, 201, service.createTopic(requireString(b, "name"), intField(b, "partitions", 6),
                        intField(b, "replicationFactor", 3), intField(b, "minInsyncReplicas", 2)));
            } else {
                send(ex, 405, error("use GET or POST"));
            }
            return;
        }
        String topic = p[2];
        if (p.length == 3) {
            requireMethod(method, "GET");
            send(ex, 200, service.topic(topic));
        } else if (p.length == 4 && p[3].equals("produce")) {
            requireMethod(method, "POST");
            Map<String, Object> b = body(ex);
            Acks acks = Acks.parse(b.get("acks") == null ? "all" : String.valueOf(b.get("acks")));
            List<LogService.Produce> records = new ArrayList<>();
            if (b.get("records") instanceof List<?> list) {
                for (Object o : list) {
                    if (!(o instanceof Map<?, ?> m)) {
                        throw new IllegalArgumentException("records must be objects");
                    }
                    @SuppressWarnings("unchecked")
                    Map<String, Object> rm = (Map<String, Object>) m;
                    records.add(record(rm));
                }
            } else if (b.containsKey("records")) {
                throw new IllegalArgumentException("records must be a list");
            } else {
                records.add(record(b));
            }
            if (records.isEmpty() || records.size() > 10_000) {
                throw new IllegalArgumentException("send 1 to 10,000 records");
            }
            List<Object> results = service.produce(topic, records, acks);
            boolean anyError = results.stream().anyMatch(r -> !"NONE".equals(((Map<?, ?>) r).get("error")));
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("acks", acks.label());
            out.put("results", results);
            send(ex, anyError ? 503 : 200, out);
        } else if (p.length == 4 && p[3].equals("partitions")) {
            requireMethod(method, "POST");
            send(ex, 200, service.addPartitions(topic, intField(body(ex), "total", -1)));
        } else if (p.length == 6 && p[3].equals("partitions") && p[5].equals("records")) {
            requireMethod(method, "GET");
            Map<String, String> q = query(ex);
            send(ex, 200, service.fetch(topic, parseInt(p[4], "partition"), parseLong(q.getOrDefault("offset", "0"),
                    "offset"), (int) Math.min(1000, parseLong(q.getOrDefault("max", "100"), "max"))));
        } else {
            send(ex, 404, error("unknown route"));
        }
    }

    private static LogService.Produce record(Map<String, Object> m) {
        if (!m.containsKey("key") && !m.containsKey("value")) {
            throw new IllegalArgumentException("a record needs a key or a value"); // else a typo writes a tombstone
        }
        Object key = m.get("key");
        Object value = m.get("value");
        if (key != null && !(key instanceof String)) {
            throw new IllegalArgumentException("key must be a string");
        }
        if (value != null && !(value instanceof String)) {
            throw new IllegalArgumentException("value must be a string (send JSON as a string)");
        }
        Object part = m.get("partition");
        int partition = -1;
        if (part != null) {
            if (!(part instanceof Long l) || l < 0 || l > Integer.MAX_VALUE) {
                throw new IllegalArgumentException("partition must be a partition number");
            }
            partition = (int) (long) l;
        }
        return new LogService.Produce((String) key, (String) value, partition);
    }

    private void groups(HttpExchange ex, String method, String[] p) throws IOException {
        if (p.length < 3) {
            send(ex, 404, error("unknown route"));
            return;
        }
        String group = p[2];
        if (p.length == 3) {
            requireMethod(method, "GET");
            send(ex, 200, service.describe(group));
        } else if (p.length == 4 && p[3].equals("members")) {
            requireMethod(method, "POST");
            Map<String, Object> b = body(ex);
            List<String> topics = new ArrayList<>();
            if (b.get("topics") instanceof List<?> list) {
                for (Object o : list) {
                    topics.add(String.valueOf(o));
                }
            }
            if (topics.isEmpty()) {
                throw new IllegalArgumentException("topics is required");
            }
            send(ex, 201, service.join(group, topics, optString(b, "assignor"), optString(b, "protocol")));
        } else if (p.length == 5 && p[3].equals("members")) {
            requireMethod(method, "DELETE");
            send(ex, 200, service.leave(group, p[4]));
        } else if (p.length == 6 && p[3].equals("members") && p[5].equals("poll")) {
            requireMethod(method, "POST");
            long max = longField(body(ex), "max", 100);
            if (max < 1 || max > 1000) {
                throw new IllegalArgumentException("max must be 1 to 1000");
            }
            send(ex, 200, service.poll(group, p[4], (int) max));
        } else if (p.length == 6 && p[3].equals("members") && p[5].equals("commit")) {
            requireMethod(method, "POST");
            Map<String, Object> b = body(ex);
            Map<String, Long> offsets = null;
            if (b.get("offsets") instanceof Map<?, ?> m) {
                offsets = new LinkedHashMap<>();
                for (Map.Entry<?, ?> e : m.entrySet()) {
                    if (!(e.getValue() instanceof Long l) || l < 0) {
                        throw new IllegalArgumentException("offsets must be whole numbers");
                    }
                    offsets.put(String.valueOf(e.getKey()), l);
                }
            } else if (b.containsKey("offsets")) {
                throw new IllegalArgumentException("offsets must be an object such as {\"events-0\": 42}");
            }
            send(ex, 200, service.commit(group, p[4], offsets));
        } else {
            send(ex, 404, error("unknown route"));
        }
    }

    private void brokers(HttpExchange ex, String method, String[] p) throws IOException {
        if (p.length == 2) {
            requireMethod(method, "GET");
            send(ex, 200, service.brokers());
        } else if (p.length == 4 && (p[3].equals("crash") || p[3].equals("restart"))) {
            requireMethod(method, "POST");
            int id = parseInt(p[2], "broker id");
            send(ex, 200, p[3].equals("crash") ? service.crash(id) : service.restart(id));
        } else {
            send(ex, 404, error("unknown route"));
        }
    }

    private void metricsEndpoint(HttpExchange ex, String method) throws IOException {
        requireMethod(method, "GET");
        service.refreshGauges();
        byte[] bytes = metrics.scrape().getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "text/plain; version=0.0.4; charset=utf-8");
        STATUS.set(200);
        ex.sendResponseHeaders(200, bytes.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(bytes);
        }
    }

    // ------------------------------------------------------------------ helpers

    /** Thrown for a wrong HTTP method; answered with 405. */
    private static final class WrongMethod extends IllegalArgumentException {
        WrongMethod(String message) {
            super(message);
        }
    }

    /** Thrown for a body over the limit; answered with 413. */
    private static final class BodyTooLarge extends IllegalArgumentException {
        private static final long serialVersionUID = 1L;

        BodyTooLarge() {
            super("a body has at most " + MAX_BODY_BYTES + " bytes");
        }
    }

    private static void requireMethod(String method, String wanted) {
        if (!method.equals(wanted)) {
            throw new WrongMethod("use " + wanted);
        }
    }

    private static Map<String, Object> body(HttpExchange ex) throws IOException {
        String raw;
        try (InputStream in = ex.getRequestBody()) {
            byte[] bytes = in.readNBytes(MAX_BODY_BYTES + 1);
            if (bytes.length > MAX_BODY_BYTES) {
                in.transferTo(OutputStream.nullOutputStream()); // read on, so that the caller gets the answer
                throw new BodyTooLarge();
            }
            raw = new String(bytes, StandardCharsets.UTF_8);
        }
        if (raw.isBlank()) {
            return Map.of();
        }
        return Json.parseObject(raw);
    }

    private static Map<String, String> query(HttpExchange ex) {
        Map<String, String> out = new LinkedHashMap<>();
        String q = ex.getRequestURI().getRawQuery();
        if (q == null) {
            return out;
        }
        for (String pair : q.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0) {
                out.put(URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8),
                        URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8));
            }
        }
        return out;
    }

    private static int parseInt(String s, String what) {
        long v = parseLong(s, what);
        if (v > Integer.MAX_VALUE) {
            throw new IllegalArgumentException(what + " is too large");
        }
        return (int) v;
    }

    private static long parseLong(String s, String what) {
        try {
            long v = Long.parseLong(s);
            if (v < 0) {
                throw new IllegalArgumentException(what + " must not be negative");
            }
            return v;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(what + " must be a whole number");
        }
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

    private static int intField(Map<String, Object> body, String field, int dflt) {
        long v = longField(body, field, dflt);
        if (v < Integer.MIN_VALUE || v > Integer.MAX_VALUE) {
            throw new IllegalArgumentException(field + " is out of range");
        }
        return (int) v;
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
