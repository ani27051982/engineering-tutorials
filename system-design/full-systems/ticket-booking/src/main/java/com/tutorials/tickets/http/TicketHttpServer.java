// Author: Animesh Kumar Dubey
package com.tutorials.tickets.http;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.tutorials.tickets.booking.Booking;
import com.tutorials.tickets.booking.BookingService;
import com.tutorials.tickets.catalog.City;
import com.tutorials.tickets.catalog.RowDef;
import com.tutorials.tickets.catalog.Screen;
import com.tutorials.tickets.catalog.Show;
import com.tutorials.tickets.catalog.Venue;
import com.tutorials.tickets.flash.LoadShedder.Priority;
import com.tutorials.tickets.flash.SeatMapCache;
import com.tutorials.tickets.flash.WaitingRoom;
import com.tutorials.tickets.inventory.HoldService;
import com.tutorials.tickets.inventory.SeatStatus;
import com.tutorials.tickets.metrics.Metrics;
import com.tutorials.tickets.service.TicketPlatform;
import com.tutorials.tickets.tickets.GateVerifier;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * HTTP API of the ticket platform (JSON in and out, wall-clock time).
 *
 * <ul>
 *   <li>{@code GET /health}, {@code GET /metrics} (Prometheus text)</li>
 *   <li>{@code GET /cities}, {@code GET /shows?city=MUM}, {@code GET /shows/{showId}}</li>
 *   <li>{@code GET /shows/{showId}/seats}: the seat map from the cache (one letter per
 *       seat, F free, H held, S sold, row by row); {@code ?since=VERSION} returns only the
 *       changes after that version, or 410 when the client is too far behind</li>
 *   <li>{@code POST /waiting-room/{showId}/join} {@code {"userId":"u1"}} and
 *       {@code GET /waiting-room/{showId}/status?userId=u1}: hot shows only; once admitted
 *       the status carries the admission token to send as {@code X-Admission-Token}</li>
 *   <li>{@code POST /holds} {@code {"userId":"u1","showId":"...","seats":["E7","E8"]}}:
 *       201 held, 400 no such seat or too many, 409 taken, 422 would strand a single seat,
 *       429 seat cap, 403 no admission token for a hot show, 503 hold node down</li>
 *   <li>{@code DELETE /holds/{token}?showId=...}: releases a hold</li>
 *   <li>{@code POST /bookings} {@code {"userId":"u1","showId":"...","holdToken":"h_..."}}
 *       with header {@code Idempotency-Key}: runs the booking saga (pay, confirm, issue
 *       tickets); 201 confirmed, 402 declined, 409 hold expired (nothing charged) or seats
 *       lost (refunded), 502 payment failed; the same key again answers 200 with
 *       {@code Idempotent-Replayed: true}, and 422 when it comes with another hold</li>
 *   <li>{@code GET /bookings/{id}}, {@code POST /bookings/{id}/cancel} (revoke the tickets,
 *       refund, put the seats back on sale; a repeat gets the same answer; 409 when the
 *       booking was never confirmed or a ticket was used at a gate): only with the header {@code X-Hold-Token}, the hold token the booking
 *       was made with. Booking ids are counted (bk-1, bk-2, ...), so an id alone proves
 *       nothing; anyone without the token gets the same 404 as for an unknown id</li>
 *   <li>{@code POST /gate/verify} {@code {"showId":"...","gateId":"g1","qr":"..."}}: the
 *       offline gate check; {@code POST /gate/sync} {@code {"showId":"..."}}: the gates
 *       exchange their scans and learn the cancelled tickets</li>
 *   <li>{@code GET /nodes}, {@code POST /nodes/{id}/crash}, {@code POST /nodes/{id}/restart}</li>
 *   <li>{@code POST /faults} {@code {"paymentDecline":0.1,"paymentTimeout":0.1}}</li>
 *   <li>{@code GET /audit}: seats sold twice, paid bookings without tickets, double charges,
 *       seats a refunded booking still owns</li>
 * </ul>
 *
 * <p>Holds and bookings are rate limited per user (429 with {@code Retry-After}); when too
 * many requests are in flight, browsing is shed first, then the waiting room, then
 * checkout (503 with {@code Retry-After}). Every response carries {@code X-Request-Id};
 * every request writes one JSON log line with it. The user id in the body stands in for an
 * authenticated session. A body over {@value #MAX_BODY_BYTES} bytes is refused with 413.
 *
 * @author Animesh Kumar Dubey
 */
public final class TicketHttpServer {

    /** Header carrying the request id. */
    public static final String REQUEST_ID = "X-Request-Id";
    /** Header with the hold token that proves a booking is the caller's. */
    public static final String HOLD_TOKEN = "X-Hold-Token";
    /** Largest request body read; every body of this API is far smaller. */
    public static final int MAX_BODY_BYTES = 64 * 1024;

    /** Every route the metrics know. A path the client made up must not become a new series. */
    private static final Set<String> ROUTES = Set.of("GET /health", "GET /metrics", "GET /cities", "GET /shows",
            "GET /shows/{id}", "GET /shows/{id}/seats", "POST /waiting-room/{id}/join",
            "GET /waiting-room/{id}/status", "POST /holds", "DELETE /holds/{id}", "POST /bookings",
            "GET /bookings/{id}", "POST /bookings/{id}/cancel", "POST /gate/verify", "POST /gate/sync", "GET /nodes",
            "POST /nodes/{id}/crash", "POST /nodes/{id}/restart", "POST /faults", "GET /audit");

    // Per-request state lives in locals and these ThreadLocals, never in HttpExchange
    // attributes: those are shared by the whole context on JDK 21.
    private static final ThreadLocal<Integer> STATUS = new ThreadLocal<>();
    private static final ThreadLocal<String> BOOKING = new ThreadLocal<>();
    private static final ThreadLocal<String> FAILURE = new ThreadLocal<>();

    private final HttpServer server;
    private final ExecutorService executor;
    private final TicketPlatform p;
    private final Metrics metrics;
    private final Consumer<String> log;
    private final AtomicLong requestIds = new AtomicLong();

    /**
     * Creates and binds (but does not start) the server.
     *
     * @param port     TCP port on 127.0.0.1; 0 picks a free one
     * @param platform the platform
     * @param metrics  registry served on {@code /metrics} (platform metrics registered)
     * @param log      receives one JSON line per request
     * @throws IOException if the port cannot be bound
     */
    public TicketHttpServer(int port, TicketPlatform platform, Metrics metrics, Consumer<String> log)
            throws IOException {
        System.setProperty("sun.net.httpserver.nodelay", "true"); // no 40 ms Nagle delay on keep-alive
        // A client that sends half a request, or never reads its answer, would keep a thread for
        // ever: after this many seconds the server closes the connection.
        System.setProperty("sun.net.httpserver.maxReqTime", "10");
        System.setProperty("sun.net.httpserver.maxRspTime", "30");
        this.p = platform;
        this.metrics = metrics;
        this.log = log;
        this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        // Many more threads than the shed limit: a request has to reach a thread before the
        // shedder can count and refuse it. With fewer threads than the limit the rest would wait
        // unseen in the executor's queue, browsing and checkout alike, and nothing would be shed.
        int threads = 4 * platform.settings().shedLimit;
        ThreadPoolExecutor pool = new ThreadPoolExecutor(threads, threads, 10, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>());
        pool.allowCoreThreadTimeOut(true);
        this.executor = pool;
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
        BOOKING.remove();
        FAILURE.remove();
        String method = ex.getRequestMethod();
        // The look-behind matters: without it a path of 100,000 slashes and one letter costs the
        // regex engine a try from every slash, which is minutes of CPU for one request.
        String[] path = ex.getRequestURI().getPath().replaceAll("(?<!/)/+$", "").split("/");
        String route = routeLabel(method, path);
        Priority priority = priority(method, path);
        boolean admitted = enter(priority);
        try {
            if (!admitted) {
                ex.getResponseHeaders().set("Retry-After", "1");
                try (ex) {
                    send(ex, 503, error("busy: " + priority.name().toLowerCase() + " requests are shed, retry"));
                }
            } else {
                dispatch(ex, method, path);
            }
        } finally {
            if (admitted) {
                p.inFlight().decrementAndGet();
            }
            int status = STATUS.get();
            String bookingId = BOOKING.get();
            String failure = FAILURE.get();
            STATUS.remove();
            BOOKING.remove();
            FAILURE.remove();
            long micros = (System.nanoTime() - started) / 1000;
            metrics.counter("tickets_http_requests_total", "HTTP requests by route and status", "route", route,
                    "status", Integer.toString(status)).inc();
            metrics.histogram("tickets_http_request_seconds", "HTTP request latency by route", "route", route)
                    .record(micros);
            Map<String, Object> line = new LinkedHashMap<>();
            line.put("ts", Instant.now().toString());
            line.put("level", status >= 500 ? "ERROR" : status >= 400 ? "WARN" : "INFO");
            line.put("msg", "request");
            line.put("requestId", requestId);
            if (bookingId != null) {
                line.put("bookingId", bookingId);
            }
            line.put("method", method);
            // a hold token is a key to the hold and its booking, so it stays out of the log
            boolean secret = path.length > 2 && path[1].equals("holds");
            line.put("path", secret ? "/holds/{token}" : ex.getRequestURI().getPath());
            line.put("route", route);
            line.put("status", status);
            line.put("latencyMs", micros / 1000.0);
            if (failure != null) {
                line.put("error", failure);
            }
            log.accept(Json.write(line));
        }
    }

    /**
     * Asks the shedder and counts the request in one step, so that two requests cannot both
     * take the last place. A refused request is not counted: a flood of browsing that is shed
     * must not push the load over the checkout limit.
     */
    private synchronized boolean enter(Priority priority) {
        if (priority != null && !p.shedder().admit(priority, p.inFlight().get())) {
            return false;
        }
        p.inFlight().incrementAndGet();
        return true;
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
     * @param path   path split on "/"
     * @return the shedding class of the route, or null for routes never shed (health,
     *         metrics, operations)
     */
    static Priority priority(String method, String[] path) {
        if (path.length < 2) {
            return null;
        }
        return switch (path[1]) {
            case "holds", "bookings" -> Priority.CHECKOUT;
            case "waiting-room" -> Priority.QUEUE;
            case "cities", "shows" -> Priority.BROWSE;
            default -> null;
        };
    }

    /**
     * @param method HTTP method
     * @param p      path split on "/"
     * @return the route with ids replaced by {id}, or {@code other} for anything that is not a
     *         route of this API: the label set stays fixed whatever paths a scanner tries
     */
    static String routeLabel(String method, String[] p) {
        if (p.length > 4) {
            return "other";
        }
        StringBuilder b = new StringBuilder(method).append(' ');
        for (int i = 1; i < p.length; i++) {
            boolean id = i == 2 && List.of("shows", "holds", "bookings", "nodes", "waiting-room").contains(p[1]);
            b.append('/').append(id ? "{id}" : p[i]);
        }
        return ROUTES.contains(b.toString()) ? b.toString() : "other";
    }

    private void dispatch(HttpExchange ex, String method, String[] path) throws IOException {
        try (ex) {
            try {
                String head = path.length < 2 ? "" : path[1];
                switch (head) {
                    case "health" -> send(ex, 200, Map.of("status", "ok"));
                    case "metrics" -> metricsEndpoint(ex, method);
                    case "cities" -> get(ex, method, this::cities);
                    case "shows" -> shows(ex, method, path);
                    case "waiting-room" -> waitingRoom(ex, method, path);
                    case "holds" -> holds(ex, method, path);
                    case "bookings" -> bookings(ex, method, path);
                    case "gate" -> gate(ex, method, path);
                    case "nodes" -> nodes(ex, method, path);
                    case "faults" -> faults(ex, method);
                    case "audit" -> get(ex, method, this::audit);
                    default -> send(ex, 404, error("unknown route"));
                }
            } catch (NoSuchElementException e) {
                send(ex, 404, error(e.getMessage()));
            } catch (IllegalArgumentException e) {
                send(ex, 400, error(e.getMessage()));
            } catch (BookingService.CheckoutException e) {
                send(ex, e.httpStatus(), error(e.getMessage()));
            } catch (TooLargeException e) {
                send(ex, 413, error(e.getMessage()));
            } catch (RuntimeException e) {
                // A bug or a broken dependency: the client gets an answer, the log gets the reason.
                FAILURE.set(e.toString());
                send(ex, 500, error("internal error"));
            }
        }
    }

    private interface Body {
        Object get();
    }

    private void get(HttpExchange ex, String method, Body body) throws IOException {
        if (!method.equals("GET")) {
            send(ex, 405, error("use GET"));
            return;
        }
        send(ex, 200, body.get());
    }

    // ---- catalogue and seat maps -----------------------------------------------------

    private Object cities() {
        List<Object> out = new ArrayList<>();
        for (City c : p.catalog().cities()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", c.id());
            m.put("name", c.name());
            m.put("region", c.region());
            m.put("shows", p.catalog().showsInCity(c.id()).size());
            out.add(m);
        }
        return Map.of("cities", out);
    }

    private void shows(HttpExchange ex, String method, String[] path) throws IOException {
        if (!method.equals("GET")) {
            send(ex, 405, error("use GET"));
            return;
        }
        Map<String, String> q = query(ex);
        if (path.length == 2) {
            String city = q.get("city");
            if (city == null || p.catalog().city(city) == null) {
                throw new IllegalArgumentException("city is required, one of " + cityIds());
            }
            List<Object> out = new ArrayList<>();
            for (Show s : p.catalog().showsInCity(city)) {
                out.add(showView(s));
            }
            send(ex, 200, Map.of("city", city, "shows", out));
        } else if (path.length == 3) {
            Show s = show(path[2]);
            Map<String, Object> v = showView(s);
            int[] c = p.counts(s.id());
            v.put("free", c[0]);
            v.put("held", c[1]);
            v.put("sold", c[2]);
            send(ex, 200, v);
        } else if (path.length == 4 && path[3].equals("seats")) {
            seatMap(ex, show(path[2]), q.get("since"));
        } else {
            send(ex, 404, error("unknown route"));
        }
    }

    private List<String> cityIds() {
        List<String> ids = new ArrayList<>();
        for (City c : p.catalog().cities()) {
            ids.add(c.id());
        }
        return ids;
    }

    private Show show(String id) {
        Show s = p.catalog().show(id);
        if (s == null) {
            throw new NoSuchElementException("no show " + id);
        }
        return s;
    }

    private Map<String, Object> showView(Show s) {
        Venue v = p.catalog().venue(s.venueId());
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", s.id());
        m.put("title", s.title());
        m.put("city", s.cityId());
        m.put("venue", v.name());
        m.put("screen", s.screenId());
        m.put("startsAt", Instant.ofEpochSecond(s.startsAtEpochS()).toString());
        m.put("seats", p.catalog().screenOf(s.id()).capacity());
        m.put("waitingRoom", p.room(s.id()) != null);
        m.put("holdNode", p.router().nodeFor(p.router().unitKey(s.id(), 0, 1)));
        return m;
    }

    private void seatMap(HttpExchange ex, Show s, String since) throws IOException {
        long now = p.nowMicros();
        if (since != null) {
            long v;
            try {
                v = Long.parseLong(since);
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("since must be a version number");
            }
            List<SeatMapCache.Delta> d = p.seatMaps().deltasSince(s.id(), v);
            if (d == null) {
                send(ex, 410, error("too far behind: fetch the whole seat map again"));
                return;
            }
            Screen screen = p.catalog().screenOf(s.id());
            List<Object> changes = new ArrayList<>();
            long version = v;
            for (SeatMapCache.Delta x : d) {
                changes.add(List.of(x.version(), screen.seats().get(x.seatIndex()).id(), letter(x.status())));
                version = Math.max(version, x.version());
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("showId", s.id());
            m.put("version", version);
            m.put("changes", changes);
            send(ex, 200, m);
            return;
        }
        SeatMapCache.Snapshot snap = p.seatMaps().snapshot(s.id(), now);
        Screen screen = p.catalog().screenOf(s.id());
        List<Object> rows = new ArrayList<>();
        for (int r = 0; r < screen.rows().size(); r++) {
            RowDef row = screen.rows().get(r);
            int first = screen.blockStart(r, 0);
            StringBuilder b = new StringBuilder();
            for (int i = 0; i < row.seats(); i++) {
                b.append(letter(snap.status()[first + i]));
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("row", row.label());
            m.put("category", row.category().name());
            m.put("priceMinor", row.priceMinor());
            m.put("firstSeat", screen.seats().get(first).id());
            m.put("blocks", toList(row.blocks()));
            m.put("seats", b.toString());
            rows.add(m);
        }
        Map<String, Object> counts = new LinkedHashMap<>();
        SeatMapCache.counts(snap).forEach((k, v) -> counts.put(k.name().toLowerCase(), v));
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("showId", s.id());
        m.put("version", snap.version());
        m.put("ageMs", (now - snap.builtAt()) / 1000);
        m.put("counts", counts);
        m.put("rows", rows);
        send(ex, 200, m);
    }

    private static List<Integer> toList(int[] a) {
        List<Integer> out = new ArrayList<>();
        for (int x : a) {
            out.add(x);
        }
        return out;
    }

    private static String letter(SeatStatus s) {
        return switch (s) {
            case FREE -> "F";
            case HELD -> "H";
            default -> "S";
        };
    }

    // ---- waiting room ------------------------------------------------------------------

    private void waitingRoom(HttpExchange ex, String method, String[] path) throws IOException {
        if (path.length != 4) {
            send(ex, 404, error("unknown route"));
            return;
        }
        WaitingRoom room = p.room(show(path[2]).id());
        if (room == null) {
            send(ex, 404, error("show " + path[2] + " has no waiting room; hold seats directly"));
            return;
        }
        String userId;
        if (path[3].equals("join") && method.equals("POST")) {
            userId = requireId(Json.parseObject(rawBody(ex)), "userId");
            if (room.join(userId, p.nowMicros()) == 0) {
                ex.getResponseHeaders().set("Retry-After", "60");
                send(ex, 503, error("the line is full, try again later"));
                return;
            }
        } else if (path[3].equals("status") && method.equals("GET")) {
            userId = query(ex).get("userId");
            if (userId == null) {
                throw new IllegalArgumentException("userId is required");
            }
        } else {
            send(ex, 404, error("unknown route"));
            return;
        }
        WaitingRoom.Status st = room.status(userId, p.nowMicros());
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("showId", room.showId());
        m.put("userId", userId);
        m.put("state", st.state().name());
        m.put("position", st.position());
        m.put("ahead", st.ahead());
        m.put("etaSec", Math.round(st.etaSec() * 10) / 10.0);
        if (st.token() != null) {
            m.put("admissionToken", st.token());
        }
        send(ex, path[3].equals("join") ? 202 : 200, m);
    }

    // ---- holds -------------------------------------------------------------------------

    private void holds(HttpExchange ex, String method, String[] path) throws IOException {
        if (path.length == 2 && method.equals("POST")) {
            Map<String, Object> body = Json.parseObject(rawBody(ex));
            String userId = requireId(body, "userId");
            Show s = show(requireString(body, "showId"));
            List<String> seats = stringList(body, "seats");
            if (!p.allowUser(userId)) {
                ex.getResponseHeaders().set("Retry-After", "1");
                send(ex, 429, error("too many requests for " + userId));
                return;
            }
            WaitingRoom room = p.room(s.id());
            long now = p.nowMicros();
            if (room != null && !room.verify(ex.getRequestHeaders().getFirst("X-Admission-Token"), userId, now)) {
                send(ex, 403, error("this show has a waiting room: join it and send X-Admission-Token"));
                return;
            }
            HoldService.HoldResult r = p.holds().hold(s.id(), seats, userId, now);
            if (r.outcome() == HoldService.Outcome.HELD && room != null) {
                room.finish(userId); // the shopper's slot goes to the next person in line
            }
            int status = switch (r.outcome()) {
                case HELD -> 201;
                case TAKEN -> 409;
                case ORPHAN -> 422;
                case LIMIT -> 429;
                case NODE_DOWN -> 503;
                default -> 400;
            };
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("outcome", r.outcome().name());
            if (r.token() != null) {
                m.put("holdToken", r.token());
                m.put("showId", s.id());
                m.put("seats", seats);
                m.put("expiresInSec", (r.expiresAt() - now) / 1_000_000);
            }
            if (!r.conflicts().isEmpty()) {
                m.put("conflicts", r.conflicts());
            }
            if (r.detail() != null) {
                m.put("detail", r.detail());
            }
            send(ex, status, m);
        } else if (path.length == 3 && method.equals("DELETE")) {
            Show s = show(query(ex).getOrDefault("showId", ""));
            boolean released = p.holds().release(s.id(), path[2], p.nowMicros());
            send(ex, released ? 200 : 404, Map.of("holdToken", path[2], "released", released));
        } else {
            send(ex, 404, error("unknown route"));
        }
    }

    // ---- bookings ----------------------------------------------------------------------

    private void bookings(HttpExchange ex, String method, String[] path) throws IOException {
        if (path.length == 2 && method.equals("POST")) {
            String key = ex.getRequestHeaders().getFirst("Idempotency-Key");
            if (key == null || !key.matches("[A-Za-z0-9._:-]{1,64}")) {
                throw new IllegalArgumentException("header Idempotency-Key is required (1-64 letters, digits, . _ : -)");
            }
            Map<String, Object> body = Json.parseObject(rawBody(ex));
            String userId = requireId(body, "userId");
            String showId = show(requireString(body, "showId")).id();
            String holdToken = requireString(body, "holdToken");
            if (!p.allowUser(userId)) {
                ex.getResponseHeaders().set("Retry-After", "1");
                send(ex, 429, error("too many requests for " + userId));
                return;
            }
            BookingService.Started st = p.bookings().start(userId, showId, holdToken, key, p.nowMicros());
            Booking b = st.booking();
            BOOKING.set(b.id());
            // Also on a replay: steps already done are skipped, so a resend that overtakes the
            // first request, or comes after it broke off, still gets the final answer.
            p.bookings().runToEnd(b, p::nowMicros);
            if (st.replay()) {
                ex.getResponseHeaders().set("Idempotent-Replayed", "true");
            }
            int status = st.replay() ? 200 : switch (b.status()) {
                case CONFIRMED -> 201;
                case PAYMENT_DECLINED -> 402;
                case REFUNDED -> 409;
                case PAYMENT_FAILED -> 502;
                default -> 202;
            };
            send(ex, status, bookingView(b));
        } else if (path.length == 3 && method.equals("GET")) {
            Booking b = ownBooking(ex, path[2]);
            BOOKING.set(b.id());
            send(ex, 200, bookingView(b));
        } else if (path.length == 4 && path[3].equals("cancel") && method.equals("POST")) {
            Booking b = ownBooking(ex, path[2]);
            BOOKING.set(b.id());
            List<String> revoked;
            try {
                revoked = p.bookings().cancel(b.id(), p.nowMicros());
            } catch (IllegalStateException e) {
                send(ex, 409, error(e.getMessage()));
                return;
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("bookingId", b.id());
            m.put("status", b.status().name());
            m.put("revokedTickets", revoked);
            send(ex, 200, m);
        } else {
            send(ex, 404, error("unknown route"));
        }
    }

    /**
     * The booking, if the caller sent the hold token it was made with. A wrong token and an
     * unknown id get the same answer, so nobody can find out which ids exist.
     */
    private Booking ownBooking(HttpExchange ex, String id) {
        Booking b = p.bookings().find(id);
        String token = ex.getRequestHeaders().getFirst(HOLD_TOKEN);
        if (b == null || token == null || !MessageDigest.isEqual(token.getBytes(StandardCharsets.UTF_8),
                b.holdToken().getBytes(StandardCharsets.UTF_8))) {
            throw new NoSuchElementException("no booking " + id + " for this " + HOLD_TOKEN + " header");
        }
        return b;
    }

    /**
     * @param b a booking
     * @return its JSON view
     */
    public static Map<String, Object> bookingView(Booking b) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("bookingId", b.id());
        m.put("status", b.status().name());
        m.put("userId", b.userId());
        m.put("showId", b.showId());
        m.put("seats", b.seatIds());
        m.put("amountMinor", b.amountMinor());
        m.put("paymentAttempts", b.paymentAttempts());
        if (b.reason() != null) {
            m.put("reason", b.reason());
        }
        List<Object> tickets = new ArrayList<>();
        for (Booking.Ticket t : b.tickets()) {
            Map<String, Object> tv = new LinkedHashMap<>();
            tv.put("ticketId", t.ticketId());
            tv.put("seatId", t.seatId());
            tv.put("qr", t.qr());
            tickets.add(tv);
        }
        m.put("tickets", tickets);
        m.put("history", b.history());
        return m;
    }

    // ---- gates, nodes, faults, audit --------------------------------------------------

    private void gate(HttpExchange ex, String method, String[] path) throws IOException {
        if (!method.equals("POST") || path.length != 3) {
            send(ex, 404, error("unknown route"));
            return;
        }
        Map<String, Object> body = Json.parseObject(rawBody(ex));
        Show s = show(requireString(body, "showId"));
        if (path[2].equals("verify")) {
            String gateId = body.containsKey("gateId") ? requireId(body, "gateId") : "g1";
            long at = body.get("atEpochSec") instanceof Long l ? l : s.startsAtEpochS() - 1_800;
            GateVerifier.Verdict v = p.gate(s.id(), gateId).scan(requireString(body, "qr"), at);
            send(ex, 200, Map.of("gateId", gateId, "verdict", v.name()));
        } else if (path[2].equals("sync")) {
            TicketPlatform.GateReport r = p.syncGates(s.id());
            send(ex, 200, Map.of("showId", s.id(), "duplicates", r.duplicates(), "revokedInside", r.revokedInside()));
        } else {
            send(ex, 404, error("unknown route"));
        }
    }

    private void nodes(HttpExchange ex, String method, String[] path) throws IOException {
        if (path.length == 2 && method.equals("GET")) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("up", p.holds().nodesUp());
            m.put("holds", p.holds().holdsPerNode());
            m.put("pins", p.router().describePins());
            send(ex, 200, m);
        } else if (path.length == 4 && method.equals("POST") && path[3].equals("crash")) {
            int lost = p.holds().crash(node(path[2]), p.nowMicros());
            send(ex, 200, Map.of("node", path[2], "holdsLost", lost));
        } else if (path.length == 4 && method.equals("POST") && path[3].equals("restart")) {
            p.holds().restart(node(path[2]), p.nowMicros());
            send(ex, 200, Map.of("node", path[2], "up", true));
        } else {
            send(ex, 404, error("unknown route"));
        }
    }

    private String node(String id) {
        if (!p.holds().nodesUp().containsKey(id)) {
            throw new NoSuchElementException("no hold node " + id);
        }
        return id;
    }

    private void faults(HttpExchange ex, String method) throws IOException {
        if (!method.equals("POST")) {
            send(ex, 405, error("use POST"));
            return;
        }
        Map<String, Object> body = Json.parseObject(rawBody(ex));
        p.gateway().declineRate = rate(body, "paymentDecline", p.gateway().declineRate);
        p.gateway().timeoutRate = rate(body, "paymentTimeout", p.gateway().timeoutRate);
        Map<String, Object> now = new LinkedHashMap<>();
        now.put("paymentDecline", p.gateway().declineRate);
        now.put("paymentTimeout", p.gateway().timeoutRate);
        send(ex, 200, now);
    }

    private Object audit() {
        BookingService.Audit a = p.bookings().audit();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("bookings", a.bookings());
        m.put("inFlight", a.inFlight());
        m.put("seatsSold", p.db().soldTotal());
        m.put("seatsSoldTwice", a.seatsSoldTwice());
        m.put("confirmedWithoutTickets", a.confirmedWithoutTickets());
        m.put("paidNotConfirmed", a.paidNotConfirmed());
        m.put("chargedTwice", a.chargedTwice());
        m.put("seatsStuck", a.seatsStuck());
        m.put("ok", a.ok());
        return m;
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
        byte[] bytes = metrics.scrape().getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "text/plain; version=0.0.4; charset=utf-8");
        STATUS.set(200);
        ex.sendResponseHeaders(200, bytes.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(bytes);
        }
    }

    // ---- helpers -----------------------------------------------------------------------

    private static Map<String, String> query(HttpExchange ex) {
        Map<String, String> out = new LinkedHashMap<>();
        String q = ex.getRequestURI().getRawQuery();
        if (q == null || q.isEmpty()) {
            return out;
        }
        for (String part : q.split("&")) {
            int eq = part.indexOf('=');
            String k = eq < 0 ? part : part.substring(0, eq);
            String v = eq < 0 ? "" : part.substring(eq + 1);
            out.put(URLDecoder.decode(k, StandardCharsets.UTF_8), URLDecoder.decode(v, StandardCharsets.UTF_8));
        }
        return out;
    }

    private static final class TooLargeException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        TooLargeException() {
            super("the body is over " + MAX_BODY_BYTES + " bytes");
        }
    }

    private static String rawBody(HttpExchange ex) throws IOException {
        InputStream in = ex.getRequestBody(); // closed with the exchange, after the answer
        byte[] bytes = in.readNBytes(MAX_BODY_BYTES + 1);
        if (bytes.length > MAX_BODY_BYTES) {
            throw new TooLargeException();
        }
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private static String requireString(Map<String, Object> body, String field) {
        if (body.get(field) instanceof String value && !value.isBlank()) {
            return value;
        }
        throw new IllegalArgumentException(field + " is required");
    }

    private static String requireId(Map<String, Object> body, String field) {
        String v = requireString(body, field);
        if (!v.matches("[A-Za-z0-9._-]{1,64}")) {
            throw new IllegalArgumentException(field + ": 1-64 letters, digits, '.', '_' or '-'");
        }
        return v;
    }

    private static List<String> stringList(Map<String, Object> body, String field) {
        if (!(body.get(field) instanceof List<?> l) || l.isEmpty()) {
            throw new IllegalArgumentException(field + " must be a non-empty list of seat ids");
        }
        List<String> out = new ArrayList<>();
        for (Object o : l) {
            if (!(o instanceof String s)) {
                throw new IllegalArgumentException(field + " must hold strings");
            }
            out.add(s);
        }
        return out;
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
