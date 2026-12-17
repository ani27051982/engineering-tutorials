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
import com.tutorials.ridesharing.pricing.FareQuote;
import com.tutorials.ridesharing.pricing.SurgeSnapshot;
import com.tutorials.ridesharing.trip.IllegalTransitionException;
import com.tutorials.ridesharing.trip.Trip;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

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
 * </ul>
 *
 * <p>Status codes: 400 bad input, 403 a driver acting on someone else's trip, 404 unknown
 * driver or trip, 409 a transition the trip's state does not allow (the body carries
 * {@code status}) or a driver going offline mid-trip.
 *
 * @author Animesh Kumar Dubey
 */
public final class RideHttpServer {

    private final HttpServer server;
    private final ExecutorService executor;
    private final RideService rides;

    /**
     * Creates and binds (but does not start) the server.
     *
     * @param port  TCP port on 127.0.0.1; 0 picks a free one
     * @param rides the service to serve
     * @throws IOException if the port cannot be bound
     */
    public RideHttpServer(int port, RideService rides) throws IOException {
        this.rides = rides;
        this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        this.executor = Executors.newFixedThreadPool(8);
        server.setExecutor(executor);
        server.createContext("/", this::route);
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
        try (exchange) {
            String[] p = exchange.getRequestURI().getPath().replaceAll("/+$", "").split("/");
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
                    default -> send(exchange, 404, error("unknown route"));
                }
            } catch (IllegalTransitionException illegal) {
                Map<String, Object> body = error(illegal.getMessage());
                body.put("status", illegal.from().name());
                send(exchange, 409, body);
            } catch (NotYourTripException notYours) {
                send(exchange, 403, error(notYours.getMessage()));
            } catch (NoSuchElementException missing) {
                send(exchange, 404, error(missing.getMessage()));
            } catch (IllegalStateException conflict) {
                send(exchange, 409, error(conflict.getMessage()));
            } catch (IllegalArgumentException bad) {
                send(exchange, 400, error(bad.getMessage()));
            }
        }
    }

    private void geohash(HttpExchange ex, String method, String[] p) throws IOException {
        if (p.length != 2 || !method.equals("GET")) {
            send(ex, 404, error("unknown route"));
            return;
        }
        Map<String, String> q = query(ex);
        GeoPoint point = new GeoPoint(parseDouble(q.get("lat"), "lat"), parseDouble(q.get("lon"), "lon"));
        int precision = q.containsKey("precision") ? (int) parseLong(q.get("precision"), "precision") : 6;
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
            Map<String, String> q = query(ex);
            GeoPoint point = new GeoPoint(parseDouble(q.get("lat"), "lat"), parseDouble(q.get("lon"), "lon"));
            int k = q.containsKey("k") ? (int) parseLong(q.get("k"), "k") : 3;
            send(ex, 200, searchJson(rides.nearbyDrivers(point, k)));
            return;
        }
        if (p.length == 4 && p[3].equals("location") && method.equals("PUT")) {
            GeoPoint at = point(body(ex), null);
            String cell = rides.updateLocation(p[2], at);
            send(ex, 200, Map.of("driverId", p[2], "cell", cell, "status", rides.driverStatus(p[2]).name()));
            return;
        }
        if (p.length == 3 && method.equals("GET")) {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("driverId", p[2]);
            out.put("status", rides.driverStatus(p[2]).name());
            rides.driverLocation(p[2]).ifPresent(l -> out.put("location", pointJson(l)));
            send(ex, 200, out);
            return;
        }
        if (p.length == 3 && method.equals("DELETE")) {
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
        Map<String, Object> b = body(ex);
        send(ex, 200, quoteJson(rides.quote(point(b, "pickup"), point(b, "dropoff"))));
    }

    private void surge(HttpExchange ex, String method, String[] p) throws IOException {
        if (p.length != 3 || !method.equals("GET")) {
            send(ex, 404, error("unknown route"));
            return;
        }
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
            Map<String, Object> b = body(ex);
            Trip trip = rides.requestRide(requireString(b, "riderId"), point(b, "pickup"), point(b, "dropoff"));
            send(ex, 201, tripJson(trip));
            return;
        }
        if (p.length == 3 && method.equals("GET")) {
            send(ex, 200, tripJson(rides.trip(p[2])));
            return;
        }
        if (p.length == 4 && method.equals("POST")) {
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
                    yield rides.cancel(id, reason instanceof String s ? s : null);
                }
                default -> null;
            };
            if (trip == null) {
                send(ex, 404, error("unknown route"));
            } else {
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
            return Json.parseObject(new String(in.readAllBytes(), StandardCharsets.UTF_8));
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

    private static long parseLong(String s, String what) {
        try {
            return Long.parseLong(s);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(what + " must be a whole number");
        }
    }

    private static void send(HttpExchange exchange, int status, Object body) throws IOException {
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
