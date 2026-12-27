package com.tutorials.changelog.http;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.tutorials.changelog.CatalogService;
import com.tutorials.changelog.app.AppServer;
import com.tutorials.changelog.db.CacheKeys;
import com.tutorials.changelog.db.Change;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * The HTTP API of {@link CatalogService}. The README lists the routes. Every answer carries
 * {@code X-Request-Id}, and every request writes one JSON log line with it.
 *
 * @author Animesh Kumar Dubey
 */
public final class CatalogHttpServer {

    static {
        // The JDK server sends headers and body in two writes. With Nagle's algorithm on, the
        // second one waits for the client's delayed ACK, about 40 ms per request.
        System.setProperty("sun.net.httpserver.nodelay", "true");
        // Off by default in the JDK: sixteen clients that announce a body and never send it would
        // hold every request thread for as long as they stay connected. With this limit the server
        // closes a connection whose request has not arrived completely after 10 seconds.
        System.setProperty("sun.net.httpserver.maxReqTime", "10");
    }

    private static final int MAX_BODY = 16 * 1024;

    private record Reply(int status, String type, String body) {
        static Reply json(int status, Object body) {
            return new Reply(status, "application/json", Json.write(body));
        }
    }

    private final HttpServer server;
    private final ExecutorService workers = Executors.newFixedThreadPool(16);
    private final CatalogService service;
    private final Consumer<String> log;
    private final AtomicLong requests = new AtomicLong();

    /**
     * Binds the port, but does not answer yet.
     *
     * @param port    port on 127.0.0.1, 0 for a free one
     * @param service what to serve
     * @param log     receives one JSON line per request
     * @throws IOException if the port cannot be bound
     */
    public CatalogHttpServer(int port, CatalogService service, Consumer<String> log) throws IOException {
        this.service = service;
        this.log = log;
        this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        server.setExecutor(workers);
        server.createContext("/", this::serve);
    }

    /** Starts answering. */
    public void start() {
        server.start();
    }

    /** Stops the server. The service goes on. */
    public void stop() {
        server.stop(0);
        workers.shutdownNow();
    }

    /** @return the bound port */
    public int port() {
        return server.getAddress().getPort();
    }

    private void serve(HttpExchange ex) throws IOException {
        long began = System.nanoTime();
        String id = ex.getRequestHeaders().getFirst("X-Request-Id");
        if (id == null || !id.matches("[A-Za-z0-9._-]{1,64}")) {
            id = "req-" + requests.incrementAndGet();
        }
        String path = ex.getRequestURI().getPath();
        Reply reply;
        try {
            reply = route(ex, ex.getRequestMethod() + " " + path);
        } catch (RuntimeException e) {
            int status = e instanceof NoSuchElementException ? 404 : e instanceof IllegalArgumentException ? 400 : 500;
            reply = Reply.json(status, Map.of("error", String.valueOf(e.getMessage())));
        }
        Map<String, Object> line = new LinkedHashMap<>();
        line.put("msg", "request");
        line.put("requestId", id);
        line.put("method", ex.getRequestMethod());
        line.put("path", path);
        line.put("status", reply.status());
        line.put("latencyMs", (System.nanoTime() - began) / 1_000 / 1_000.0);
        log.accept(Json.write(line));
        byte[] bytes = reply.body().getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("X-Request-Id", id);
        ex.getResponseHeaders().set("Content-Type", reply.type());
        ex.sendResponseHeaders(reply.status(), bytes.length);
        ex.getResponseBody().write(bytes);
        ex.close();
    }

    private Reply route(HttpExchange ex, String call) throws IOException {
        String[] part = call.split("/");
        switch (call) {
            case "GET /health":
                return Reply.json(200, Map.of("status", "ok"));
            case "GET /metrics":
                return new Reply(200, "text/plain; version=0.0.4; charset=utf-8", service.metrics());
            case "GET /stats":
                return Reply.json(200, service.stats());
            case "GET /check":
                return Reply.json(200, service.check());
            case "POST /admin/drain":
                return Reply.json(200, Map.of("settled", service.drain()));
            case "POST /admin/log/truncate":
                service.truncateLog();
                return Reply.json(200, Map.of("log", "truncated"));
            case "POST /admin/app/crash-next-write":
                int step = number(body(ex), "atStep", 2);
                service.crashNextWrite(step);
                return Reply.json(200, Map.of("nextWriteDiesAtStep", step));
            case "POST /admin/invalidator/stop":
                service.stopInvalidator();
                return Reply.json(200, Map.of("invalidator", "stopped"));
            case "POST /admin/invalidator/start":
                service.startInvalidator(number(body(ex), "crashAtStep", 0));
                return Reply.json(200, Map.of("invalidator", "started"));
            default:
                break;
        }
        if (part.length == 3 && part[0].equals("GET ") && part[1].equals("categories")) {
            return read("category", part[2], CacheKeys.category(name(part[2])));
        }
        if (part.length == 3 && part[1].equals("items")) {
            return item(ex, part[0].strip(), name(part[2]));
        }
        if (part.length == 5 && call.startsWith("POST /admin/nodes/")) {
            service.node(part[3], part[4]);
            return Reply.json(200, Map.of("node", part[3], "action", part[4]));
        }
        return Reply.json(404, Map.of("error", "unknown route"));
    }

    private Reply item(HttpExchange ex, String method, String id) throws IOException {
        boolean deleteKeys = switch (String.valueOf(ex.getRequestURI().getQuery())) {
            case "null", "delete=both" -> true;
            case "delete=log" -> false;
            default -> throw new IllegalArgumentException("the only query is delete=both or delete=log");
        };
        switch (method) {
            case "GET":
                return read("id", id, CacheKeys.item(id));
            case "PUT":
                Map<String, Object> body = body(ex);
                if (!(body.get("value") instanceof String value)) {
                    throw new IllegalArgumentException("value must be a string");
                }
                Object category = body.get("category");
                return written(service.write(id, category == null ? null : name(category.toString()), value,
                        deleteKeys));
            case "DELETE":
                return written(service.remove(id, deleteKeys).orElseThrow(
                        () -> new NoSuchElementException("no item " + id)));
            default:
                return Reply.json(405, Map.of("error", "use GET, PUT or DELETE"));
        }
    }

    private Reply read(String field, String name, String key) {
        AppServer.Answer answer = service.read(key);
        if (answer.value() == null) {
            throw new NoSuchElementException("no " + key);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put(field, name);
        out.put("value", answer.value());
        out.put("version", answer.version());
        out.put("source", CatalogService.label(answer.source()));
        out.put("node", service.nodeOf(key));
        return Reply.json(200, out);
    }

    private static Reply written(Change change) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("version", change.version());
        out.put("logPartition", change.partition());
        out.put("logPosition", change.position());
        out.put("oldKeys", CacheKeys.of(change).stream().toList());
        return Reply.json(200, out);
    }

    /** Names become cache keys and metric-free log text, so they stay short and simple. */
    private static String name(String text) {
        if (!text.matches("[A-Za-z0-9._-]{1,64}")) {
            throw new IllegalArgumentException("names have 1 to 64 letters, digits or . _ -");
        }
        return text;
    }

    private static int number(Map<String, Object> body, String field, int normal) {
        Object value = body.getOrDefault(field, (long) normal);
        if (!(value instanceof Long n) || n < 0 || n > 1_000_000) {
            throw new IllegalArgumentException(field + " must be a whole number from 0 to 1000000");
        }
        return n.intValue();
    }

    private static Map<String, Object> body(HttpExchange ex) throws IOException {
        byte[] bytes = ex.getRequestBody().readNBytes(MAX_BODY + 1);
        if (bytes.length > MAX_BODY) {
            throw new IllegalArgumentException("the body is larger than 16 KiB");
        }
        String text = new String(bytes, StandardCharsets.UTF_8);
        return text.isBlank() ? Map.of() : Json.parseFlat(text);
    }
}
