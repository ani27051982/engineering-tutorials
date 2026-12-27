package com.tutorials.ridesharing.http;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.tutorials.ridesharing.RideService;
import com.tutorials.ridesharing.dispatch.NotYourTripException;
import com.tutorials.ridesharing.geo.BoundingBox;
import com.tutorials.ridesharing.geo.GeoPoint;
import com.tutorials.ridesharing.geo.Geohash;
import com.tutorials.ridesharing.index.NearbyDriver;
import com.tutorials.ridesharing.index.SearchResult;
import com.tutorials.ridesharing.metrics.Metrics;
import com.tutorials.ridesharing.pricing.FareQuote;
import com.tutorials.ridesharing.pricing.SurgeSnapshot;
import com.tutorials.ridesharing.trip.IllegalTransitionException;
import com.tutorials.ridesharing.trip.Trip;
import com.tutorials.ridesharing.trip.TripStatus;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * HTTP API for the ride service (the service around the five examples).
 *
 * <ul>
 *   <li>{@code GET /geohash?lat=..&lon=..&precision=6} - the cell, its box and its 8 neighbours</li>
 *   <li>{@code PUT /drivers/{d}/location} {@code {"lat":52.52,"lon":13.405}} - location ping (goes online)</li>
 *   <li>{@code GET /drivers/{d}} - status and location</li>
 *   <li>{@code DELETE /drivers/{d}} - go offline (409 while holding a trip)</li>
 *   <li>{@code GET /drivers/nearby?lat=..&lon=..&k=3} - nearest available drivers</li>
 *   <li>{@code POST /quotes} {@code {"pickup":{"lat":..,"lon":..},"dropoff":{..}}} - upfront fare</li>
 *   <li>{@code GET /surge/{cell}} - demand, supply and multiplier of a surge zone</li>
 *   <li>{@code POST /trips} {@code {"riderId":"r1","pickup":{..},"dropoff":{..}}} -> 201, matched if possible</li>
 *   <li>{@code GET /trips/{t}}</li>
 *   <li>{@code POST /trips/{t}/rematch} - try again to find a driver</li>
 *   <li>{@code POST /trips/{t}/decline|arrive|start|complete} {@code {"driverId":"d1"}}</li>
 *   <li>{@code POST /trips/{t}/cancel} {@code {"reason":"rider changed plans"}}</li>
 *   <li>{@code GET /metrics} - Prometheus text: pings, trip requests, transitions, drivers and
 *       trips by status, request latency per operation</li>
 * </ul>
 *
 * <p>{@code POST /trips} honours an {@code Idempotency-Key} header: a retry with the same key
 * returns the trip the first call created (200 and {@code Idempotent-Replay: true}) instead
 * of creating a second one. Every response carries {@code X-Request-Id} (the caller's, or a
 * new one) and every request writes one JSON log line with it.
 *
 * <p>Status codes: 400 bad input, 403 a driver acting on someone else's trip, 404 unknown
 * driver or trip, 409 a transition the trip's state does not allow (the body carries
 * {@code status}) or a driver going offline mid-trip, 413 a body above 64 KB, 422 an
 * {@code Idempotency-Key} reused for another pickup or drop-off, 500 a bug in the server.
 *
 * <p>There is no login: the rider and driver ids in the path and body are taken as they come.
 * A real service reads them from a verified token before it moves, matches or cancels anything.
 *
 * @author Animesh Kumar Dubey
 */
public final class RideHttpServer {

    static {
        // The JDK server sends headers and body in two writes; with Nagle's algorithm on,
        // the second waits for the client's delayed ACK (about 40 ms per request).
        if (System.getProperty("sun.net.httpserver.nodelay") == null) {
            System.setProperty("sun.net.httpserver.nodelay", "true");
        }
        // Without a limit, eight clients that announce a body and never send it hold all eight
        // request threads for as long as they stay connected. The JDK server closes a connection
        // whose request has not arrived completely after this many seconds.
        if (System.getProperty("sun.net.httpserver.maxReqTime") == null) {
            System.setProperty("sun.net.httpserver.maxReqTime", "10");
        }
    }

    /** Largest request body read into memory; every valid body is far smaller. */
    static final int MAX_BODY_BYTES = 64 * 1024;

    /** Longest rider id, driver id, cancel reason or idempotency key. */
    static final int MAX_TEXT = 128;

    private final HttpServer server;
    private final ExecutorService executor;
    private final RideService rides;
    private final Metrics metrics;
    private final Consumer<String> log;
    private final Clock clock;
    private final AtomicLong requestIds = new AtomicLong();

    /**
     * Per-request state. HttpExchange attributes are NOT per request on JDK 21 (they live in
     * the shared HttpContext), so concurrent requests would overwrite each other's start
     * time. A request runs start to finish on one executor thread, so a ThreadLocal is safe.
     */
    private static final class RequestState {
        final long started = System.nanoTime();
        String requestId;
        String op = "other";
        Integer status;
        String error;
    }

    private static final class BodyTooLargeException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        BodyTooLargeException() {
            super("the body must be at most " + MAX_BODY_BYTES + " bytes");
        }
    }

    private final ThreadLocal<RequestState> current = new ThreadLocal<>();

    /**
     * Creates and binds (but does not start) the server, with its own metrics and no log.
     *
     * @param port  TCP port on 127.0.0.1; 0 picks a free one
     * @param rides the service to serve
     * @throws IOException if the port cannot be bound
     */
    public RideHttpServer(int port, RideService rides) throws IOException {
        this(port, rides, new Metrics(), line -> { }, Clock.systemUTC());
    }

    /**
     * Creates and binds (but does not start) the server.
     *
     * @param port    TCP port on 127.0.0.1; 0 picks a free one
     * @param rides   the service to serve
     * @param metrics registry served at {@code /metrics}
     * @param log     receives one JSON line per request
     * @param clock   timestamps of log lines
     * @throws IOException if the port cannot be bound
     */
    public RideHttpServer(int port, RideService rides, Metrics metrics, Consumer<String> log, Clock clock)
            throws IOException {
        this.rides = rides;
        this.metrics = metrics;
        this.log = log;
        this.clock = clock;
        metrics.gauge("rides_drivers", "Known drivers by status", () -> {
            Map<com.tutorials.ridesharing.dispatch.DriverStatus, Long> n =
                    new EnumMap<>(com.tutorials.ridesharing.dispatch.DriverStatus.class);
            for (var st : com.tutorials.ridesharing.dispatch.DriverStatus.values()) {
                n.put(st, 0L);
            }
            rides.drivers().values().forEach(st -> n.merge(st, 1L, Long::sum));
            List<Metrics.Sample> out = new ArrayList<>();
            n.forEach((st, v) -> out.add(new Metrics.Sample(Map.of("status", st.name()), v)));
            return out;
        });
        metrics.gauge("rides_trips", "Trips by status", () -> {
            Map<TripStatus, Long> n = new EnumMap<>(TripStatus.class);
            for (TripStatus st : TripStatus.values()) {
                n.put(st, 0L);
            }
            rides.trips().values().forEach(t -> n.merge(t.status(), 1L, Long::sum));
            List<Metrics.Sample> out = new ArrayList<>();
            n.forEach((st, v) -> out.add(new Metrics.Sample(Map.of("status", st.name()), v)));
            return out;
        });
        this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        this.executor = Executors.newFixedThreadPool(8);
        server.setExecutor(executor);
        server.createContext("/", this::route);
    }

    /** @return the metrics registry served at {@code /metrics} */
    public Metrics metrics() {
        return metrics;
    }

    /** Starts accepting requests on a background thread pool. */
    public void start() {
        server.start();
    }

    /** Stops the server immediately and releases its threads. */
    public void stop() {
        server.stop(0);
        executor.shutdownNow();
    }

    /** @return the bound port (useful when constructed with port 0) */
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
            handleOrFail(exchange, state);
        } finally {
            if (state.status == null) {
                observe(exchange, 500); // the connection broke while the body was read
            }
            current.remove();
        }
    }

    /** Not a catch on route()'s try: that one runs after the exchange is closed, too late to answer. */
    private void handleOrFail(HttpExchange exchange, RequestState state) throws IOException {
        try {
            handle(exchange);
        } catch (RuntimeException bug) {
            // Without an answer the client could not tell a bug in here from a lost connection.
            if (state.status == null) {
                state.error = bug.toString();
                send(exchange, 500, error("internal error"));
            }
        }
    }

    /**
     * The path between its slashes, without trailing ones; element 0 is the empty text before
     * the first slash. A loop, because the regular expression {@code /+$} takes quadratic
     * time on a long run of slashes in the middle of a path.
     */
    private static String[] segments(String path) {
        int end = path.length();
        while (end > 0 && path.charAt(end - 1) == '/') {
            end--;
        }
        return path.substring(0, end).split("/");
    }

    private void handle(HttpExchange exchange) throws IOException {
        String[] p = segments(exchange.getRequestURI().getPath());
        String method = exchange.getRequestMethod();
        try {
            if (p.length < 2) {
                send(exchange, 404, error("unknown route"));
                return;
            }
            switch (p[1]) {
                case "geohash" -> geohash(exchange, method, p);
                case "drivers" -> drivers(exchange, method, p);
                case "quotes" -> quotes(exchange, method, p);
                case "surge" -> surge(exchange, method, p);
                case "trips" -> trips(exchange, method, p);
                case "metrics" -> metricsPage(exchange, method, p);
                default -> send(exchange, 404, error("unknown route"));
            }
        } catch (IllegalTransitionException illegal) {
            Map<String, Object> body = error(illegal.getMessage());
            body.put("status", illegal.from().name());
            send(exchange, 409, body);
        } catch (NotYourTripException notYours) {
            send(exchange, 403, error(notYours.getMessage()));
        } catch (BodyTooLargeException tooLarge) {
            send(exchange, 413, error(tooLarge.getMessage()));
        } catch (RideService.KeyReusedException reused) {
            send(exchange, 422, error(reused.getMessage()));
        } catch (NoSuchElementException missing) {
            send(exchange, 404, error(missing.getMessage()));
        } catch (IllegalStateException conflict) {
            send(exchange, 409, error(conflict.getMessage()));
        } catch (IllegalArgumentException bad) {
            send(exchange, 400, error(bad.getMessage()));
        }
    }

    private void metricsPage(HttpExchange ex, String method, String[] p) throws IOException {
        if (p.length != 2 || !method.equals("GET")) {
            send(ex, 404, error("unknown route"));
            return;
        }
        current.get().op = "metrics";
        byte[] bytes = metrics.scrape().getBytes(StandardCharsets.UTF_8);
        observe(ex, 200);
        ex.getResponseHeaders().set("Content-Type", "text/plain; version=0.0.4; charset=utf-8");
        ex.sendResponseHeaders(200, bytes.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(bytes);
        }
    }

    private void observe(HttpExchange exchange, int status) {
        RequestState state = current.get();
        state.status = status;
        long micros = (System.nanoTime() - state.started) / 1000;
        metrics.histogram("rides_request_latency_seconds", "HTTP request latency by operation", "op", state.op)
                .record(micros);
        metrics.counter("rides_http_responses_total", "HTTP responses by operation and status class",
                "op", state.op, "code", (status / 100) + "xx").inc();
        Map<String, Object> line = new LinkedHashMap<>();
        line.put("ts", clock.instant().toString());
        line.put("level", status >= 500 ? "ERROR" : status >= 400 ? "WARN" : "INFO");
        line.put("msg", "request");
        line.put("requestId", state.requestId);
        line.put("method", exchange.getRequestMethod());
        line.put("path", exchange.getRequestURI().getPath());
        line.put("op", state.op);
        line.put("status", status);
        line.put("latencyMs", micros / 1000.0);
        if (state.error != null) {
            line.put("error", state.error);
        }
        log.accept(Json.write(line));
    }

    private void geohash(HttpExchange ex, String method, String[] p) throws IOException {
        if (p.length != 2 || !method.equals("GET")) {
            send(ex, 404, error("unknown route"));
            return;
        }
        current.get().op = "geohash";
        Map<String, String> q = query(ex);
        GeoPoint point = new GeoPoint(parseDouble(q.get("lat"), "lat"), parseDouble(q.get("lon"), "lon"));
        int precision = q.containsKey("precision") ? parseInt(q.get("precision"), "precision") : 6;
        String hash = Geohash.encode(point, precision);
        BoundingBox box = Geohash.decode(hash);
        long[] size = Geohash.cellSizeMetres(hash);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("geohash", hash);
        out.put("box", Map.of("minLat", box.minLat(), "minLon", box.minLon(),
                "maxLat", box.maxLat(), "maxLon", box.maxLon()));
        out.put("heightMetres", size[0]);
        out.put("widthMetres", size[1]);
        out.put("neighbours", Geohash.neighbours(hash));
        send(ex, 200, out);
    }

    private void drivers(HttpExchange ex, String method, String[] p) throws IOException {
        if (p.length == 3 && p[2].equals("nearby") && method.equals("GET")) {
            current.get().op = "nearby";
            Map<String, String> q = query(ex);
            GeoPoint point = new GeoPoint(parseDouble(q.get("lat"), "lat"), parseDouble(q.get("lon"), "lon"));
            int k = q.containsKey("k") ? parseInt(q.get("k"), "k") : 3;
            send(ex, 200, searchJson(rides.nearbyDrivers(point, k)));
            return;
        }
        if (p.length == 4 && p[3].equals("location") && method.equals("PUT")) {
            current.get().op = "ping";
            if (p[2].isBlank() || p[2].length() > MAX_TEXT || p[2].equals("nearby")) {
                throw new IllegalArgumentException("a driver id has 1 to " + MAX_TEXT
                        + " characters and is not \"nearby\", which is the search's path");
            }
            GeoPoint at = point(body(ex), null);
            String cell = rides.updateLocation(p[2], at);
            metrics.counter("rides_location_pings_total", "Driver location pings applied").inc();
            send(ex, 200, Map.of("driverId", p[2], "cell", cell, "status", rides.driverStatus(p[2]).name()));
            return;
        }
        if (p.length == 3 && method.equals("GET")) {
            current.get().op = "get_driver";
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("driverId", p[2]);
            out.put("status", rides.driverStatus(p[2]).name());
            rides.driverLocation(p[2]).ifPresent(l -> out.put("location", pointJson(l)));
            send(ex, 200, out);
            return;
        }
        if (p.length == 3 && method.equals("DELETE")) {
            current.get().op = "offline";
            rides.goOffline(p[2]);
            send(ex, 200, Map.of("driverId", p[2], "status", rides.driverStatus(p[2]).name()));
            return;
        }
        send(ex, 404, error("unknown route"));
    }

    private void quotes(HttpExchange ex, String method, String[] p) throws IOException {
        if (p.length != 2 || !method.equals("POST")) {
            send(ex, 404, error("unknown route"));
            return;
        }
        current.get().op = "quote";
        Map<String, Object> b = body(ex);
        send(ex, 200, quoteJson(rides.quote(point(b, "pickup"), point(b, "dropoff"))));
    }

    private void surge(HttpExchange ex, String method, String[] p) throws IOException {
        if (p.length != 3 || !method.equals("GET")) {
            send(ex, 404, error("unknown route"));
            return;
        }
        current.get().op = "surge";
        SurgeSnapshot s = rides.surge(p[2]);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("cell", s.cell());
        out.put("demand", s.demand());
        out.put("supply", s.supply());
        out.put("surgePercent", s.surgePercent());
        send(ex, 200, out);
    }

    private void trips(HttpExchange ex, String method, String[] p) throws IOException {
        if (p.length == 2 && method.equals("POST")) {
            current.get().op = "request_trip";
            Map<String, Object> b = body(ex);
            String key = ex.getRequestHeaders().getFirst("Idempotency-Key");
            if (key != null && (key.isBlank() || key.length() > MAX_TEXT)) {
                throw new IllegalArgumentException("Idempotency-Key must be 1 to " + MAX_TEXT + " characters");
            }
            RideService.Requested r = rides.requestRide(requireString(b, "riderId"), point(b, "pickup"),
                    point(b, "dropoff"), key);
            String result = !r.created() ? "replay" : r.trip().driverId() != null ? "matched" : "unmatched";
            metrics.counter("rides_trip_requests_total", "Trip requests by outcome", "result", result).inc();
            if (!r.created()) {
                ex.getResponseHeaders().set("Idempotent-Replay", "true");
            }
            send(ex, r.created() ? 201 : 200, tripJson(r.trip()));
            return;
        }
        if (p.length == 3 && method.equals("GET")) {
            current.get().op = "get_trip";
            send(ex, 200, tripJson(rides.trip(p[2])));
            return;
        }
        if (p.length == 4 && method.equals("POST")) {
            current.get().op = "trip_action";
            String id = p[2];
            Trip trip = switch (p[3]) {
                case "rematch" -> {
                    rides.rematch(id);
                    yield rides.trip(id);
                }
                case "decline" -> rides.decline(id, requireString(body(ex), "driverId"));
                case "arrive" -> rides.arrive(id, requireString(body(ex), "driverId"));
                case "start" -> rides.start(id, requireString(body(ex), "driverId"));
                case "complete" -> rides.complete(id, requireString(body(ex), "driverId"));
                case "cancel" -> {
                    Object reason = body(ex).get("reason");
                    if (reason instanceof String s && s.length() > MAX_TEXT) {
                        throw new IllegalArgumentException("reason must be at most " + MAX_TEXT + " characters");
                    }
                    yield rides.cancel(id, reason instanceof String s ? s : null);
                }
                default -> null;
            };
            if (trip == null) {
                send(ex, 404, error("unknown route"));
            } else {
                metrics.counter("rides_trip_actions_total", "Trip actions applied, by action", "action", p[3]).inc();
                send(ex, 200, tripJson(trip));
            }
            return;
        }
        send(ex, 404, error("unknown route"));
    }

    // ---------------------------------------------------------------- JSON shapes

    private static Map<String, Object> tripJson(Trip t) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("tripId", t.id());
        m.put("riderId", t.riderId());
        m.put("status", t.status().name());
        m.put("pickup", pointJson(t.pickup()));
        m.put("dropoff", pointJson(t.dropoff()));
        m.put("driverId", t.driverId());
        if (t.driverId() != null) {
            m.put("driverDistanceMetres", t.driverDistanceMetres());
            m.put("etaSeconds", t.etaSeconds());
        }
        m.put("declinedBy", new ArrayList<>(t.declinedBy()).stream().sorted().toList());
        m.put("quote", quoteJson(t.quote()));
        if (t.cancelReason() != null) {
            m.put("cancelReason", t.cancelReason());
        }
        List<Object> history = new ArrayList<>();
        for (Trip.Transition tr : t.history()) {
            Map<String, Object> h = new LinkedHashMap<>();
            h.put("status", tr.status().name());
            h.put("at", tr.at().toString());
            h.put("note", tr.note());
            history.add(h);
        }
        m.put("history", history);
        return m;
    }

    private static Map<String, Object> quoteJson(FareQuote q) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("surgeCell", q.surgeCell());
        m.put("straightMetres", q.straightMetres());
        m.put("roadMetres", q.roadMetres());
        m.put("durationSeconds", q.durationSeconds());
        m.put("baseCents", q.baseCents());
        m.put("distanceCents", q.distanceCents());
        m.put("timeCents", q.timeCents());
        m.put("surgePercent", q.surgePercent());
        m.put("totalCents", q.totalCents());
        return m;
    }

    private static Map<String, Object> searchJson(SearchResult r) {
        List<Object> drivers = new ArrayList<>();
        for (NearbyDriver d : r.drivers()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("driverId", d.driverId());
            m.put("distanceMetres", d.distanceMetres());
            m.put("location", pointJson(d.location()));
            drivers.add(m);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("drivers", drivers);
        out.put("rings", r.rings());
        out.put("cellsScanned", r.cellsScanned());
        return out;
    }

    private static Map<String, Object> pointJson(GeoPoint p) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("lat", p.lat());
        m.put("lon", p.lon());
        return m;
    }

    // ---------------------------------------------------------------- helpers

    /** Reads {@code {"lat":..,"lon":..}} from {@code field}, or from the body itself when field is null. */
    @SuppressWarnings("unchecked")
    private static GeoPoint point(Map<String, Object> body, String field) {
        Object raw = field == null ? body : body.get(field);
        if (!(raw instanceof Map<?, ?> m)) {
            throw new IllegalArgumentException(field + " must be an object with lat and lon");
        }
        Map<String, Object> obj = (Map<String, Object>) m;
        return new GeoPoint(number(obj.get("lat"), "lat"), number(obj.get("lon"), "lon"));
    }

    private static double number(Object value, String what) {
        if (value instanceof Number n) {
            return n.doubleValue();
        }
        throw new IllegalArgumentException(what + " must be a number");
    }

    private static Map<String, Object> body(HttpExchange ex) throws IOException {
        try (InputStream in = ex.getRequestBody()) {
            byte[] bytes = in.readNBytes(MAX_BODY_BYTES + 1);
            if (bytes.length > MAX_BODY_BYTES) {
                throw new BodyTooLargeException();
            }
            return Json.parseObject(new String(bytes, StandardCharsets.UTF_8));
        }
    }

    private static Map<String, String> query(HttpExchange ex) {
        Map<String, String> out = new LinkedHashMap<>();
        String raw = ex.getRequestURI().getRawQuery();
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

    private static String requireString(Map<String, Object> body, String field) {
        if (body.get(field) instanceof String value && !value.isBlank()) {
            if (value.length() > MAX_TEXT) {
                throw new IllegalArgumentException(field + " must be at most " + MAX_TEXT + " characters");
            }
            return value;
        }
        throw new IllegalArgumentException(field + " is required");
    }

    private static double parseDouble(String s, String what) {
        if (s == null) {
            throw new IllegalArgumentException(what + " is required");
        }
        try {
            return Double.parseDouble(s);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(what + " must be a number");
        }
    }

    private static int parseInt(String s, String what) {
        try {
            return Integer.parseInt(s); // refuses what does not fit an int, instead of cutting bits off
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(what + " must be a whole number of at most 32 bits");
        }
    }

    private void send(HttpExchange exchange, int status, Object body) throws IOException {
        byte[] bytes = Json.write(body).getBytes(StandardCharsets.UTF_8);
        observe(exchange, status);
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
