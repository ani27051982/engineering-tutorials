package com.tutorials.parking.http;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.tutorials.parking.core.Garage;
import com.tutorials.parking.core.OffsetClock;
import com.tutorials.parking.metrics.Metrics;
import com.tutorials.parking.model.GeoPoint;
import com.tutorials.parking.model.SpotType;
import com.tutorials.parking.model.Vehicle;
import com.tutorials.parking.model.VehicleType;
import com.tutorials.parking.partition.PartitionMap;
import com.tutorials.parking.search.SearchService;
import com.tutorials.parking.sensor.SensorService;
import com.tutorials.parking.service.ParkingService;
import com.tutorials.parking.service.Response;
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
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * HTTP API of the parking system (see the README's API table). Every response carries
 * {@code X-Request-Id}; every request writes one JSON log line with the request id, route,
 * status, latency and, for gate calls, the site, gate, ticket and result.
 *
 * @author Animesh Kumar Dubey
 */
public final class ParkingHttpServer {

    /** Header carrying the request id. */
    public static final String REQUEST_ID = "X-Request-Id";
    /** Header carrying the idempotency key. */
    public static final String IDEMPOTENCY_KEY = "Idempotency-Key";

    private static final Set<String> ROUTES = Set.of("GET /health", "GET /metrics", "GET /search", "GET /sites",
            "GET /sites/{site}/boards", "POST /sites/{site}/entries", "POST /sites/{site}/exits",
            "POST /sites/{site}/reservations", "POST /sites/{site}/sensors", "GET /tickets/{id}",
            "GET /tickets/{id}/quote", "POST /tickets/{id}/payments", "POST /tickets/{id}/lost",
            "GET /reservations/{id}", "GET /admin/audit", "GET /admin/faults", "POST /admin/faults",
            "DELETE /admin/faults", "POST /admin/clock");

    /** Seconds a client has to send a complete request, headers and body. */
    static final int MAX_REQUEST_SECONDS = 10;

    // Per-request state lives in locals and these ThreadLocals, never in HttpExchange
    // attributes: on JDK 21 those belong to the shared HttpContext, not to the request.
    private static final ThreadLocal<Integer> STATUS = new ThreadLocal<>();
    private static final ThreadLocal<Map<String, Object>> EXTRA = new ThreadLocal<>();

    private final HttpServer server;
    private final ExecutorService executor;
    private final ParkingService service;
    private final SearchService search;
    private final Map<String, SensorService> sensors;
    private final PartitionMap partitions;
    private final OffsetClock clock;
    private final Metrics metrics;
    private final Consumer<String> log;
    private final long feedLagMillis;
    private final AtomicLong requestIds = new AtomicLong();

    /**
     * Creates and binds (but does not start) the server.
     *
     * @param port          TCP port on 127.0.0.1; 0 picks a free one
     * @param service       site service
     * @param search        central search
     * @param sensors       sensor service per site
     * @param partitions    site to partition map
     * @param clock         the demo clock (movable with POST /admin/clock)
     * @param metrics       registry served on /metrics
     * @param feedLagMillis the search feed delay, used for the safety margin
     * @param log           receives one JSON line per request
     * @throws IOException if the port cannot be bound
     */
    public ParkingHttpServer(int port, ParkingService service, SearchService search, Map<String, SensorService> sensors,
                             PartitionMap partitions, OffsetClock clock, Metrics metrics, long feedLagMillis,
                             Consumer<String> log) throws IOException {
        // Both are read once, when the first HttpServer of the JVM is created.
        System.setProperty("sun.net.httpserver.nodelay", "true"); // no 40 ms Nagle delay on keep-alive
        // Without a limit, 32 clients that never finish their body hold all 32 threads for ever.
        System.setProperty("sun.net.httpserver.maxReqTime", Integer.toString(MAX_REQUEST_SECONDS));
        this.service = service;
        this.search = search;
        this.sensors = sensors;
        this.partitions = partitions;
        this.clock = clock;
        this.metrics = metrics;
        this.feedLagMillis = feedLagMillis;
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

    /** Stops the server and its threads. */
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
        EXTRA.set(new LinkedHashMap<>());
        // The look-behind matters: without it a path of thousands of slashes and one letter costs the
        // regex engine a try from every slash, which is minutes of CPU for one request.
        String[] p = ex.getRequestURI().getPath().replaceAll("(?<!/)/+$", "").split("/");
        String routeLabel = routeLabel(ex.getRequestMethod(), p);
        try {
            dispatch(ex, ex.getRequestMethod(), p);
        } finally {
            int status = STATUS.get();
            Map<String, Object> extra = EXTRA.get();
            STATUS.remove();
            EXTRA.remove();
            long micros = (System.nanoTime() - started) / 1000;
            metrics.counter("http_requests_total", "HTTP requests by route and status", "route", routeLabel,
                    "status", Integer.toString(status)).inc();
            metrics.histogram("http_request_seconds", "HTTP request latency by route", "route", routeLabel)
                    .record(micros);
            Map<String, Object> line = new LinkedHashMap<>();
            line.put("ts", Instant.now().toString());
            line.put("level", status >= 500 ? "ERROR" : status >= 400 ? "WARN" : "INFO");
            line.put("msg", "request");
            line.put("requestId", requestId);
            line.put("method", ex.getRequestMethod());
            line.put("path", ex.getRequestURI().getPath());
            line.put("route", routeLabel);
            line.put("status", status);
            line.putAll(extra);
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
     * @return the route with its ids replaced by placeholders, or {@code other} for anything the
     *         API does not have: a label made from what clients send would add a time series, and
     *         a histogram, for every path a scanner tries
     */
    static String routeLabel(String method, String[] p) {
        StringBuilder b = new StringBuilder(method).append(' ');
        for (int i = 1; i < p.length; i++) {
            String seg = p[i];
            if (i == 2 && p[1].equals("sites")) {
                seg = "{site}";
            } else if (i == 2 && (p[1].equals("tickets") || p[1].equals("reservations"))) {
                seg = "{id}";
            }
            b.append('/').append(seg);
        }
        String label = b.toString();
        return ROUTES.contains(label) ? label : "other";
    }

    private void dispatch(HttpExchange ex, String method, String[] p) throws IOException {
        try (ex) {
            try {
                String head = p.length < 2 ? "" : p[1];
                switch (head) {
                    case "health" -> send(ex, 200, Map.of("status", "ok"));
                    case "metrics" -> metricsEndpoint(ex, method);
                    case "sites" -> sites(ex, method, p);
                    case "tickets" -> tickets(ex, method, p);
                    case "reservations" -> reservations(ex, method, p);
                    case "search" -> search(ex, method);
                    case "admin" -> admin(ex, method, p);
                    default -> send(ex, 404, error("NOT_FOUND", "no route " + ex.getRequestURI().getPath()));
                }
            } catch (MethodNotAllowed e) {
                send(ex, 405, error("METHOD_NOT_ALLOWED", e.getMessage()));
            } catch (NoSuchElementException e) {
                send(ex, 404, error("NOT_FOUND", e.getMessage()));
            } catch (IllegalArgumentException | ClassCastException e) {
                send(ex, 400, error("BAD_REQUEST", e.getMessage()));
            } catch (RuntimeException e) {
                EXTRA.get().put("exception", e.toString()); // for the log, not for the client
                send(ex, 500, error("INTERNAL", "unexpected error; the log has it under this X-Request-Id"));
            }
        }
    }

    private void sites(HttpExchange ex, String method, String[] p) throws IOException {
        if (p.length == 2) {
            requireGet(method);
            List<Object> out = new ArrayList<>();
            for (Garage g : service.garages().values()) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("site", g.id());
                m.put("name", g.layout().name());
                m.put("partition", partitions.partitionOf(g.id()));
                m.put("floors", g.layout().floors());
                m.put("capacity", g.size());
                m.put("free", g.freeTotal());
                Map<String, Object> byType = new LinkedHashMap<>();
                for (SpotType t : SpotType.values()) {
                    byType.put(t.label(), g.free(t) + "/" + g.layout().capacity(t));
                }
                m.put("freeByType", byType);
                m.put("occupancy", Math.round(g.occupancy() * 1000) / 1000.0);
                out.add(m);
            }
            send(ex, 200, Map.of("sites", out));
            return;
        }
        String site = p[2];
        String what = p.length > 3 ? p[3] : "";
        Map<String, Object> extra = EXTRA.get();
        extra.put("site", site);
        switch (what) {
            case "boards" -> {
                requireGet(method);
                send(ex, 200, Map.of("site", site, "floors", service.boards(site)));
            }
            case "entries" -> {
                requirePost(method);
                Map<String, Object> b = Json.parseObject(body(ex));
                String gate = str(b, "gateId", "G1");
                Vehicle v = new Vehicle(str(b, "plate", null), VehicleType.parse(str(b, "vehicleType", "car")),
                        bool(b, "electric"), bool(b, "wantsCharging"), bool(b, "accessiblePermit"));
                Response r = service.enter(site, gate, v, str(b, "reservationId", null),
                        ex.getRequestHeaders().getFirst(IDEMPOTENCY_KEY));
                extra.put("gate", gate);
                extra.put("plate", v.plate());
                reply(ex, r, extra);
            }
            case "exits" -> {
                requirePost(method);
                Map<String, Object> b = Json.parseObject(body(ex));
                String gate = str(b, "gateId", "X1");
                String ticketId = str(b, "ticketId", null);
                if (ticketId == null) {
                    throw new IllegalArgumentException("ticketId is required");
                }
                Response r = service.exit(site, gate, ticketId, number(b, "kWh"),
                        ex.getRequestHeaders().getFirst(IDEMPOTENCY_KEY));
                extra.put("gate", gate);
                reply(ex, r, extra);
            }
            case "reservations" -> {
                requirePost(method);
                Map<String, Object> b = Json.parseObject(body(ex));
                long startIn = (long) number(b, "startInSeconds");
                Response r = service.reserve(site, SpotType.parse(str(b, "spotType", "compact")),
                        clock.nowMillis() + startIn * 1000);
                reply(ex, r, extra);
            }
            case "sensors" -> {
                requirePost(method);
                Map<String, Object> b = Json.parseObject(body(ex));
                Garage g = service.garage(site);
                int spot = g.indexOf(str(b, "spot", ""));
                if (spot < 0) {
                    throw new IllegalArgumentException("unknown spot " + b.get("spot"));
                }
                String action = sensors.get(site).reading(spot, bool(b, "occupied"));
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("spot", g.info(spot).id());
                m.put("action", action);
                m.put("state", g.slot(spot).state().label());
                send(ex, 200, m);
            }
            default -> send(ex, 404, error("NOT_FOUND", "no route"));
        }
    }

    private void tickets(HttpExchange ex, String method, String[] p) throws IOException {
        if (p.length < 3) {
            send(ex, 404, error("NOT_FOUND", "ticket id missing"));
            return;
        }
        String id = p[2];
        String what = p.length > 3 ? p[3] : "";
        Map<String, Object> extra = EXTRA.get();
        extra.put("ticketId", id);
        switch (what) {
            case "" -> {
                requireGet(method);
                var t = service.ticket(id);
                send(ex, 200, service.ticketView(t, service.garage(t.siteId())));
            }
            case "quote" -> {
                requireGet(method);
                String kwh = query(ex).get("kWh");
                reply(ex, service.quote(id, kwh == null ? 0 : inRange("kWh", Double.parseDouble(kwh))), extra);
            }
            case "payments" -> {
                requirePost(method);
                Map<String, Object> b = Json.parseObject(body(ex));
                reply(ex, service.pay(id, number(b, "kWh"), ex.getRequestHeaders().getFirst(IDEMPOTENCY_KEY)), extra);
            }
            case "lost" -> {
                requirePost(method);
                reply(ex, service.reportLost(id), extra);
            }
            default -> send(ex, 404, error("NOT_FOUND", "no route"));
        }
    }

    private void reservations(HttpExchange ex, String method, String[] p) throws IOException {
        requireGet(method);
        if (p.length < 3) {
            send(ex, 404, error("NOT_FOUND", "reservation id missing"));
            return;
        }
        reply(ex, service.reservation(p[2]), EXTRA.get());
    }

    private void search(HttpExchange ex, String method) throws IOException {
        requireGet(method);
        long t0 = System.nanoTime();
        Map<String, String> q = query(ex);
        GeoPoint at = new GeoPoint(Double.parseDouble(q.getOrDefault("lat", "0")),
                Double.parseDouble(q.getOrDefault("lon", "0")));
        SpotType type = SpotType.parse(q.getOrDefault("type", "compact"));
        int limit = Integer.parseInt(q.getOrDefault("limit", "3"));
        if (limit < 1 || limit > 50) {
            throw new IllegalArgumentException("limit must be 1 to 50");
        }
        boolean margin = !"false".equals(q.get("margin"));
        List<Object> hits = new ArrayList<>();
        for (SearchService.Hit h : search.nearest(at, type, limit, clock.nowMillis(), feedLagMillis, 0.5, margin)) {
            hits.add(SearchService.view(h));
        }
        metrics.histogram("parking_gate_operation_seconds", "Latency of gate operations inside the service", "op",
                "search").record((System.nanoTime() - t0) / 1000);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", type.label());
        m.put("consistency", "eventual: counts lag the garages by the feed delay");
        m.put("results", hits);
        send(ex, 200, m);
    }

    private void admin(HttpExchange ex, String method, String[] p) throws IOException {
        String what = p.length > 2 ? p[2] : "";
        switch (what) {
            case "faults" -> {
                var f = service.provider().faults();
                switch (method) {
                    case "GET" -> send(ex, 200, Map.of("payment", f.view()));
                    case "DELETE" -> {
                        f.clear();
                        send(ex, 200, Map.of("payment", f.view()));
                    }
                    case "POST" -> {
                        Map<String, Object> b = Json.parseObject(body(ex));
                        f.timeoutAfterCharge = rate(b, "timeoutAfterCharge", f.timeoutAfterCharge);
                        f.timeoutBeforeCharge = rate(b, "timeoutBeforeCharge", f.timeoutBeforeCharge);
                        f.decline = rate(b, "decline", f.decline);
                        if (b.containsKey("down")) {
                            f.down = bool(b, "down");
                        }
                        send(ex, 200, Map.of("payment", f.view()));
                    }
                    default -> throw new MethodNotAllowed("use GET, POST or DELETE");
                }
            }
            case "clock" -> {
                requirePost(method);
                Map<String, Object> b = Json.parseObject(body(ex));
                clock.advanceSeconds((long) number(b, "advanceSeconds"));
                service.tick();
                send(ex, 200, Map.of("now", Instant.ofEpochMilli(clock.nowMillis()).toString(), "offsetSeconds",
                        clock.offsetSeconds()));
            }
            case "audit" -> {
                requireGet(method);
                send(ex, 200, service.audit());
            }
            default -> send(ex, 404, error("NOT_FOUND", "no route"));
        }
    }

    private void reply(HttpExchange ex, Response r, Map<String, Object> extra) throws IOException {
        if (r.replayed()) {
            ex.getResponseHeaders().set("Idempotent-Replayed", "true");
            extra.put("replayed", true);
        }
        Object ticket = r.body().get("ticketId");
        if (ticket != null) {
            extra.put("ticketId", ticket);
        }
        Object result = r.body().containsKey("error") ? r.body().get("error") : r.body().get("result");
        if (result != null) {
            extra.put("result", result);
        }
        if (r.status() == 503) {
            ex.getResponseHeaders().set("Retry-After", "1");
        }
        send(ex, r.status(), r.body());
    }

    private void metricsEndpoint(HttpExchange ex, String method) throws IOException {
        requireGet(method);
        byte[] bytes = metrics.scrape().getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "text/plain; version=0.0.4; charset=utf-8");
        STATUS.set(200);
        ex.sendResponseHeaders(200, bytes.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(bytes);
        }
    }

    /** A route called with the wrong method. */
    private static final class MethodNotAllowed extends RuntimeException {
        private static final long serialVersionUID = 1L;

        MethodNotAllowed(String message) {
            super(message);
        }
    }

    private static void requireGet(String method) {
        if (!method.equals("GET")) {
            throw new MethodNotAllowed("use GET");
        }
    }

    private static void requirePost(String method) {
        if (!method.equals("POST")) {
            throw new MethodNotAllowed("use POST");
        }
    }

    private static Map<String, String> query(HttpExchange ex) {
        Map<String, String> m = new LinkedHashMap<>();
        String raw = ex.getRequestURI().getRawQuery();
        if (raw == null || raw.isEmpty()) {
            return m;
        }
        for (String pair : raw.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0) {
                m.put(URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8),
                        URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8));
            }
        }
        return m;
    }

    private static String body(HttpExchange ex) throws IOException {
        try (InputStream in = ex.getRequestBody()) {
            byte[] b = in.readNBytes(64 * 1024 + 1);
            if (b.length > 64 * 1024) {
                throw new IllegalArgumentException("body too large");
            }
            return new String(b, StandardCharsets.UTF_8);
        }
    }

    private static String str(Map<String, Object> b, String key, String dflt) {
        Object v = b.get(key);
        if (v == null) {
            return dflt;
        }
        if (!(v instanceof String s)) {
            throw new IllegalArgumentException(key + " must be a string");
        }
        return s;
    }

    private static boolean bool(Map<String, Object> b, String key) {
        Object v = b.get(key);
        if (v == null) {
            return false;
        }
        if (!(v instanceof Boolean x)) {
            throw new IllegalArgumentException(key + " must be true or false");
        }
        return x;
    }

    private static double number(Map<String, Object> b, String key) {
        Object v = b.get(key);
        if (v == null) {
            return 0;
        }
        if (!(v instanceof Number n)) {
            throw new IllegalArgumentException(key + " must be a number");
        }
        return inRange(key, n.doubleValue());
    }

    private static double inRange(String key, double d) {
        if (d < 0 || Double.isNaN(d) || d > 1e9) {
            throw new IllegalArgumentException(key + " must be between 0 and 1e9");
        }
        return d;
    }

    private static double rate(Map<String, Object> b, String key, double dflt) {
        if (!b.containsKey(key)) {
            return dflt;
        }
        double r = number(b, key);
        if (r > 1) {
            throw new IllegalArgumentException(key + " must be between 0 and 1");
        }
        return r;
    }

    private static Map<String, Object> error(String code, String message) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("error", code);
        m.put("message", message == null ? "" : message);
        return m;
    }

    private static void send(HttpExchange ex, int status, Object body) throws IOException {
        byte[] bytes = Json.write(body).getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json");
        STATUS.set(status);
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(bytes);
        }
    }
}
