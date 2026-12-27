// Author: Animesh Kumar Dubey
package com.tutorials.tickets.loadtest;

import com.tutorials.tickets.TicketApplication;
import com.tutorials.tickets.http.Json;
import com.tutorials.tickets.metrics.LatencyHistogram;
import com.tutorials.tickets.service.TicketPlatform;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A short load run against the real HTTP server on a free port. N client threads compete
 * for the seats of four cinema shows in one city: each reads a seat map, asks to hold 1
 * to 4 seats next to each other that looked free, and books what it holds (one booking in
 * ten is sent twice with the same Idempotency-Key, as a client does after a lost
 * response; one hold in ten is released instead). One iteration in twenty buys for the
 * hot concert through its waiting room. The payment fake declines 5% of cards and times
 * out 5% of calls.
 *
 * <p>Speed depends on the machine and is only printed. Correctness is checked: no
 * unexpected status; no seat is in two confirmed bookings; every confirmed booking has one
 * ticket per seat; a resent booking returns the same booking; {@code /audit} reports no
 * seat sold twice, no paid booking without tickets and no double charge; and
 * {@code /metrics} agrees with the clients' counts.
 *
 * @author Animesh Kumar Dubey
 */
public final class HttpLoadRun {

    /**
     * Outcome of a run.
     *
     * @param requests       requests sent (final checks excluded)
     * @param holdsTried     hold requests
     * @param holdsTaken     holds refused because a seat was taken
     * @param bookings       bookings started
     * @param confirmed      bookings confirmed
     * @param declined       bookings declined by the card
     * @param replays        bookings resent with the same key
     * @param seatsSold      seats sold
     * @param errors         unexpected answers or exceptions
     * @param seconds        wall-clock duration
     * @param requestsPerSec requests per second
     * @param p50Ms          median latency seen by the clients
     * @param p95Ms          95th percentile
     * @param p99Ms          99th percentile
     * @param problems       failed correctness checks (empty when all is well)
     */
    public record Result(int requests, int holdsTried, int holdsTaken, int bookings, int confirmed, int declined,
                         int replays, int seatsSold, int errors, double seconds, double requestsPerSec, double p50Ms,
                         double p95Ms, double p99Ms, List<String> problems) {
    }

    private static final List<String> SHOWS = List.of("shw-mum-1", "shw-mum-2", "shw-mum-4", "shw-mum-5");
    private static final String CONCERT = "shw-concert";

    private final String base;
    private final HttpClient http;
    private final int budget;
    private final AtomicInteger sent = new AtomicInteger();
    private final AtomicInteger holdsTried = new AtomicInteger();
    private final AtomicInteger holdsTaken = new AtomicInteger();
    private final AtomicInteger bookingPosts = new AtomicInteger();
    private final AtomicInteger bookings = new AtomicInteger();
    private final AtomicInteger confirmed = new AtomicInteger();
    private final AtomicInteger declined = new AtomicInteger();
    private final AtomicInteger replays = new AtomicInteger();
    private final AtomicInteger seatsSold = new AtomicInteger();
    private final AtomicInteger errors = new AtomicInteger();
    private final Map<String, String> seatOwner = new ConcurrentHashMap<>();
    private final List<String> problems = Collections.synchronizedList(new ArrayList<>());
    private final LatencyHistogram latency = new LatencyHistogram(1 << 16);

    private HttpLoadRun(String base, HttpClient http, int budget) {
        this.base = base;
        this.http = http;
        this.budget = budget;
    }

    /**
     * Runs the load.
     *
     * @param clients  concurrent client threads
     * @param requests total requests
     * @return the outcome
     * @throws Exception if the server cannot start
     */
    public static Result run(int clients, int requests) throws Exception {
        TicketPlatform.Settings settings = new TicketPlatform.Settings();
        TicketApplication.Running running = TicketApplication.start(0, settings, line -> { });
        HttpClient http = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY)
                .connectTimeout(Duration.ofSeconds(5)).build();
        String base = "http://127.0.0.1:" + running.server().port();
        try {
            HttpLoadRun run = new HttpLoadRun(base, http, requests);
            run.post("/faults", "{\"paymentDecline\":0.05,\"paymentTimeout\":0.05}", Map.of());
            long t0 = System.nanoTime();
            List<Thread> threads = new ArrayList<>();
            for (int c = 0; c < clients; c++) {
                int client = c;
                threads.add(Thread.ofPlatform().name("load-client-" + c).start(() -> run.client(client)));
            }
            for (Thread t : threads) {
                t.join();
            }
            double seconds = (System.nanoTime() - t0) / 1e9;
            run.finalChecks();
            int n = run.sent.get();
            return new Result(n, run.holdsTried.get(), run.holdsTaken.get(), run.bookings.get(),
                    run.confirmed.get(), run.declined.get(), run.replays.get(), run.seatsSold.get(),
                    run.errors.get(), round(seconds, 2), round(n / seconds, 0),
                    round(run.latency.percentileMicros(0.50) / 1000.0, 2),
                    round(run.latency.percentileMicros(0.95) / 1000.0, 2),
                    round(run.latency.percentileMicros(0.99) / 1000.0, 2), List.copyOf(run.problems));
        } finally {
            running.stop();
        }
    }

    private void client(int client) {
        SplittableRandom rnd = new SplittableRandom(18143L * 31 + client);
        int iteration = 0;
        try {
            while (sent.get() < budget) {
                String user = "lt-" + client + "-" + iteration++;
                if (rnd.nextInt(20) == 0) {
                    concert(user, rnd);
                } else {
                    cinema(user, SHOWS.get(rnd.nextInt(SHOWS.size())), rnd);
                }
            }
        } catch (Exception e) {
            errors.incrementAndGet();
            problems.add("client " + client + ": " + e);
        }
    }

    private void cinema(String user, String show, SplittableRandom rnd) throws Exception {
        HttpResponse<String> map = get("/shows/" + show + "/seats");
        if (!expect(map, 200)) {
            return;
        }
        List<String> seats = pick(Json.parseObject(map.body()), 1 + rnd.nextInt(4), rnd);
        if (seats == null) {
            return; // nothing left that fits
        }
        holdAndBook(user, show, seats, rnd, Map.of());
    }

    private void concert(String user, SplittableRandom rnd) throws Exception {
        if (!expect(post("/waiting-room/" + CONCERT + "/join", "{\"userId\":\"" + user + "\"}", Map.of()), 202)) {
            return;
        }
        String token = null;
        for (int i = 0; i < 100 && token == null; i++) {
            HttpResponse<String> st = get("/waiting-room/" + CONCERT + "/status?userId=" + user);
            if (!expect(st, 200)) {
                return;
            }
            Object t = Json.parseObject(st.body()).get("admissionToken");
            if (t instanceof String s) {
                token = s;
            } else {
                Thread.sleep(50);
            }
        }
        if (token == null) {
            errors.incrementAndGet();
            problems.add(user + " was never admitted by the waiting room");
            return;
        }
        // a seat in a random section and row; concert seats sit in rows of 25
        int section = 1 + rnd.nextInt(100);
        int row = 1 + rnd.nextInt(20);
        int first = 1 + rnd.nextInt(24);
        String prefix = String.format("S%03d-R%02d-", section, row);
        holdAndBook(user, CONCERT, List.of(prefix + first, prefix + (first + 1)), rnd,
                Map.of("X-Admission-Token", token));
    }

    private void holdAndBook(String user, String show, List<String> seats, SplittableRandom rnd,
                             Map<String, String> headers) throws Exception {
        holdsTried.incrementAndGet();
        String body = "{\"userId\":\"" + user + "\",\"showId\":\"" + show + "\",\"seats\":" + Json.write(seats) + "}";
        HttpResponse<String> h = post("/holds", body, headers);
        if (h.statusCode() == 409) {
            holdsTaken.incrementAndGet();
            return;
        }
        if (h.statusCode() == 422) {
            return; // would strand a single seat
        }
        if (!expect(h, 201)) {
            return;
        }
        String token = (String) Json.parseObject(h.body()).get("holdToken");
        if (rnd.nextInt(10) == 0) {
            expect(delete("/holds/" + token + "?showId=" + show), 200);
            return;
        }
        String key = "key-" + user;
        String bookBody = "{\"userId\":\"" + user + "\",\"showId\":\"" + show + "\",\"holdToken\":\"" + token + "\"}";
        bookingPosts.incrementAndGet();
        HttpResponse<String> b = post("/bookings", bookBody, Map.of("Idempotency-Key", key));
        if (!expect(b, 201, 402, 409, 502)) {
            return;
        }
        bookings.incrementAndGet();
        Map<String, Object> booking = Json.parseObject(b.body());
        if (b.statusCode() == 201) {
            confirmed.incrementAndGet();
            checkConfirmed(booking);
        } else if (b.statusCode() == 402) {
            declined.incrementAndGet();
        }
        if (rnd.nextInt(10) == 0) {
            replays.incrementAndGet();
            bookingPosts.incrementAndGet();
            HttpResponse<String> again = post("/bookings", bookBody, Map.of("Idempotency-Key", key));
            if (expect(again, 200)) {
                Map<String, Object> second = Json.parseObject(again.body());
                if (!second.get("bookingId").equals(booking.get("bookingId"))
                        || !second.get("status").equals(booking.get("status"))
                        || !"true".equals(again.headers().firstValue("Idempotent-Replayed").orElse(""))) {
                    errors.incrementAndGet();
                    problems.add("a resent booking did not return the same booking: " + second.get("bookingId"));
                }
            }
        }
    }

    private void checkConfirmed(Map<String, Object> booking) {
        List<?> seats = (List<?>) booking.get("seats");
        List<?> tickets = (List<?>) booking.get("tickets");
        if (tickets.size() != seats.size()) {
            errors.incrementAndGet();
            problems.add("confirmed booking " + booking.get("bookingId") + " has " + tickets.size() + " tickets for "
                    + seats.size() + " seats");
        }
        for (Object s : seats) {
            String key = booking.get("showId") + "/" + s;
            String before = seatOwner.putIfAbsent(key, (String) booking.get("bookingId"));
            if (before != null) {
                errors.incrementAndGet();
                problems.add("seat " + key + " confirmed for " + before + " and " + booking.get("bookingId"));
            }
            seatsSold.incrementAndGet();
        }
    }

    /** Seats that look free: a run of k in one row, chosen at random among the rows that have one. */
    private static List<String> pick(Map<String, Object> map, int k, SplittableRandom rnd) {
        List<?> rows = (List<?>) map.get("rows");
        int start = rnd.nextInt(rows.size());
        for (int i = 0; i < rows.size(); i++) {
            Map<?, ?> row = (Map<?, ?>) rows.get((start + i) % rows.size());
            String seats = (String) row.get("seats");
            String label = (String) row.get("row");
            List<Integer> runs = new ArrayList<>();
            for (int p = 0; p + k <= seats.length(); p++) {
                if (seats.substring(p, p + k).chars().allMatch(c -> c == 'F')) {
                    runs.add(p);
                }
            }
            if (runs.isEmpty()) {
                continue;
            }
            int p = runs.get(rnd.nextInt(runs.size()));
            List<String> ids = new ArrayList<>();
            for (int j = 0; j < k; j++) {
                ids.add(label + (p + j + 1));
            }
            return ids;
        }
        return null;
    }

    private void finalChecks() throws Exception {
        HttpResponse<String> a = get("/audit");
        Map<String, Object> audit = Json.parseObject(a.body());
        if (!Boolean.TRUE.equals(audit.get("ok"))) {
            problems.add("audit failed: " + a.body());
        }
        if (((Number) audit.get("seatsSold")).intValue() != seatsSold.get()) {
            problems.add("the server sold " + audit.get("seatsSold") + " seats, the clients were sold " + seatsSold);
        }
        // A request is counted just after its answer has gone out, so the last ones may be a moment late.
        String metrics = get("/metrics").body();
        for (int i = 0; i < 200 && bookingPosts(metrics) != bookingPosts.get(); i++) {
            Thread.sleep(20);
            metrics = get("/metrics").body();
        }
        check(metrics, "tickets_seats_sold_twice", 0);
        check(metrics, "tickets_paid_without_tickets", 0);
        check(metrics, "tickets_charged_twice", 0);
        check(metrics, "tickets_bookings_total{event=\"ended_confirmed\"}", confirmed.get());
        check(metrics, "tickets_seats_sold", seatsSold.get());
        long posts = bookingPosts(metrics);
        if (posts != bookingPosts.get()) {
            problems.add("/metrics counts " + posts + " POST /bookings, the clients sent " + bookingPosts.get());
        }
    }

    private static long bookingPosts(String metrics) {
        long posts = 0;
        for (String line : metrics.split("\n")) {
            if (line.startsWith("tickets_http_requests_total{route=\"POST /bookings\"")) {
                posts += (long) Double.parseDouble(line.substring(line.lastIndexOf(' ') + 1));
            }
        }
        return posts;
    }

    private void check(String metrics, String series, long want) {
        for (String line : metrics.split("\n")) {
            if (line.startsWith(series + " ")) {
                long got = (long) Double.parseDouble(line.substring(series.length() + 1));
                if (got != want) {
                    problems.add("/metrics " + series + " is " + got + ", expected " + want);
                }
                return;
            }
        }
        problems.add("/metrics has no " + series);
    }

    private boolean expect(HttpResponse<String> r, int... ok) {
        for (int s : ok) {
            if (r.statusCode() == s) {
                return true;
            }
        }
        errors.incrementAndGet();
        if (problems.size() < 20) {
            problems.add("unexpected " + r.statusCode() + " from " + r.request().method() + " " + r.uri().getPath()
                    + ": " + r.body());
        }
        return false;
    }

    private HttpResponse<String> get(String path) throws Exception {
        return send(HttpRequest.newBuilder(URI.create(base + path)).GET());
    }

    private HttpResponse<String> delete(String path) throws Exception {
        return send(HttpRequest.newBuilder(URI.create(base + path)).DELETE());
    }

    private HttpResponse<String> post(String path, String body, Map<String, String> headers) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path))
                .POST(HttpRequest.BodyPublishers.ofString(body)).header("Content-Type", "application/json");
        headers.forEach(b::header);
        return send(b);
    }

    private HttpResponse<String> send(HttpRequest.Builder b) throws Exception {
        long t0 = System.nanoTime();
        HttpResponse<String> r = http.send(b.timeout(Duration.ofSeconds(10)).build(),
                HttpResponse.BodyHandlers.ofString());
        latency.record((System.nanoTime() - t0) / 1000);
        sent.incrementAndGet();
        return r;
    }

    private static double round(double v, int digits) {
        double f = Math.pow(10, digits);
        return Math.round(v * f) / f;
    }
}
