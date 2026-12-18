package com.tutorials.parking.loadtest;

import com.tutorials.parking.ParkingApplication;
import com.tutorials.parking.http.Json;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.IntConsumer;

/**
 * A short load run against the real HTTP server on a free port. It checks correctness, not
 * speed. Each round, cars enter all three demo sites from many concurrent clients (some gates
 * resend the same entry, at the same moment or later, with the same Idempotency-Key), the clock
 * moves 90 minutes, some drivers pay at a pay station, and every car leaves (some exits are
 * resent, and some tickets are presented at two exit gates at once with different keys). The
 * payment provider times out on 15% of calls, before or after charging. Checks:
 * <ul>
 *   <li>no spot is ever given to two tickets (the garage's audit ledger),</li>
 *   <li>no payment intent is charged twice, and the money the gates report equals the money
 *       the provider took,</li>
 *   <li>every ticket exits exactly once; a resent request gets the stored answer,</li>
 *   <li>every request id comes back and reaches the log; {@code GET /metrics} agrees with
 *       what the clients sent.</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public final class HttpLoadRun {

    /**
     * Result of one run.
     *
     * @param requests requests sent
     * @param entered  tickets issued
     * @param full     entries refused as full
     * @param exited   tickets that left
     * @param charged  money the gates and pay stations reported, minor units
     * @param replays  answers served from the idempotency store
     * @param seconds  wall time
     * @param p50Ms    client-side median
     * @param p95Ms    client-side p95
     * @param p99Ms    client-side p99
     * @param audit    the service's own audit after the run
     * @param problems correctness problems (empty when all is well)
     */
    public record Result(int requests, int entered, int full, int exited, long charged, long replays, double seconds,
                         double p50Ms, double p95Ms, double p99Ms, Map<String, Object> audit, List<String> problems) {

        /** @return requests per second */
        public double rps() {
            return seconds == 0 ? 0 : requests / seconds;
        }

        /** @return a one-line summary */
        public String summary() {
            return String.format(Locale.ROOT,
                    "%d requests in %.2f s (%.0f/s): %d tickets, %d full, %d exits, %d replays; client p50 %.1f ms, "
                            + "p95 %.1f ms, p99 %.1f ms; double-assigned %s, double charges %s; problems %d",
                    requests, seconds, rps(), entered, full, exited, replays, p50Ms, p95Ms, p99Ms,
                    audit.get("doubleAssignedSpots"), audit.get("doubleCharges"), problems.size());
        }
    }

    private static final String[] SITES = {"s1", "s2", "s3"};

    private final HttpClient http = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY)
            .version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(5)).build();
    private final List<String> problems = Collections.synchronizedList(new ArrayList<>());
    private final Map<String, Boolean> logged = new ConcurrentHashMap<>();
    private final List<Long> latencies = Collections.synchronizedList(new ArrayList<>());
    private final Map<String, AtomicInteger> sentByRoute = new ConcurrentHashMap<>();
    private final AtomicInteger requestIds = new AtomicInteger();
    private final AtomicInteger entered = new AtomicInteger();
    private final AtomicInteger full = new AtomicInteger();
    private final AtomicInteger exited = new AtomicInteger();
    private final AtomicLong charged = new AtomicLong();
    private final AtomicLong replays = new AtomicLong();
    private final Map<String, String> ticketByKey = new ConcurrentHashMap<>();
    private final Map<String, AtomicInteger> exitsByTicket = new ConcurrentHashMap<>();
    private String base;

    private HttpLoadRun() {
    }

    /**
     * Runs the load.
     *
     * @param carsPerRound cars per round (the three demo sites hold 630)
     * @param rounds       rounds
     * @param clients      concurrent clients
     * @return the result
     * @throws Exception if the server cannot start
     */
    public static Result run(int carsPerRound, int rounds, int clients) throws Exception {
        return new HttpLoadRun().go(carsPerRound, rounds, clients);
    }

    private Result go(int cars, int rounds, int clients) throws Exception {
        var app = ParkingApplication.start(0, ParkingApplication.demoConfig(), line -> {
            if (line.contains("\"msg\":\"request\"")) {
                Object id = Json.parseObject(line).get("requestId");
                if (id != null) {
                    logged.put(id.toString(), Boolean.TRUE);
                }
            }
        });
        base = "http://127.0.0.1:" + app.server().port();
        long t0 = System.nanoTime();
        try {
            post("/admin/faults", "{\"timeoutAfterCharge\":0.08,\"timeoutBeforeCharge\":0.07}", null, "POST /admin/faults");
            for (int round = 0; round < rounds; round++) {
                int r = round;
                List<String> tickets = Collections.synchronizedList(new ArrayList<>());
                parallel(cars, clients, i -> enter(r, i, tickets));
                post("/admin/clock", "{\"advanceSeconds\":5400}", null, "POST /admin/clock");
                parallel(tickets.size(), clients, i -> payOrQuote(i, tickets.get(i)));
                parallel(tickets.size(), clients, i -> exit(r, i, tickets.get(i)));
                post("/admin/clock", "{\"advanceSeconds\":600}", null, "POST /admin/clock");
            }
            double seconds = (System.nanoTime() - t0) / 1e9;
            Map<String, Object> audit = Json.parseObject(get("/admin/audit", "GET /admin/audit").body());
            checkAudit(audit);
            checkMetricsEventually();
            int sent = requestIds.get();
            for (int attempt = 0; attempt < 40 && logged.size() < sent; attempt++) {
                Thread.sleep(50);
            }
            for (int i = 1; i <= sent; i++) {
                if (!logged.containsKey("load-" + i)) {
                    problems.add("no log line for load-" + i);
                    break;
                }
            }
            long[] sorted = latencies.stream().mapToLong(Long::longValue).toArray();
            Arrays.sort(sorted);
            return new Result(sent, entered.get(), full.get(), exited.get(), charged.get(), replays.get(), seconds,
                    pct(sorted, 0.50), pct(sorted, 0.95), pct(sorted, 0.99), audit, List.copyOf(problems));
        } finally {
            app.stop();
        }
    }

    private static void parallel(int n, int clients, IntConsumer task) throws InterruptedException {
        AtomicInteger next = new AtomicInteger();
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int c = 0; c < clients; c++) {
                pool.submit(() -> {
                    int i;
                    while ((i = next.getAndIncrement()) < n) {
                        task.accept(i);
                    }
                    return null;
                });
            }
        }
    }

    // ------------------------------------------------------------------ the three phases

    private void enter(int round, int i, List<String> tickets) {
        String site = SITES[i % SITES.length];
        String plate = "P" + round + "X" + i;
        boolean ev = i % 9 == 0;
        String type = i % 23 == 0 ? "motorcycle" : i % 11 == 0 ? "van" : "car";
        String body = "{\"gateId\":\"E" + (1 + i % 2) + "\",\"plate\":\"" + plate + "\",\"vehicleType\":\"" + type
                + "\",\"electric\":" + (ev && type.equals("car")) + ",\"wantsCharging\":" + (ev && i % 2 == 0)
                + ",\"accessiblePermit\":" + (i % 31 == 0) + "}";
        String key = "en-" + round + "-" + i;
        String path = "/sites/" + site + "/entries";
        String route = "POST /sites/{site}/entries";
        List<HttpResponse<String>> answers = new ArrayList<>();
        if (i % 10 == 0) {
            // the gate's first attempt and its retry arrive together
            CompletableFuture<HttpResponse<String>> a = CompletableFuture.supplyAsync(() -> entry(path, body, key, route));
            CompletableFuture<HttpResponse<String>> b = CompletableFuture.supplyAsync(() -> entry(path, body, key, route));
            answers.add(a.join());
            answers.add(b.join());
        } else {
            answers.add(entry(path, body, key, route));
        }
        if (i % 5 == 1) {
            answers.add(entry(path, body, key, route)); // a late retry
        }
        String ticket = null;
        for (HttpResponse<String> r : answers) {
            if (r == null) {
                continue;
            }
            Map<String, Object> m = Json.parseObject(r.body());
            if (r.statusCode() == 201) {
                String id = m.get("ticketId").toString();
                if (ticket != null && !ticket.equals(id)) {
                    problems.add(key + ": one key gave two tickets " + ticket + " and " + id);
                }
                ticket = id;
            } else if (r.statusCode() == 409 && "FULL".equals(m.get("error"))) {
                if (ticket == null) {
                    full.incrementAndGet();
                }
            } else {
                problems.add(key + ": entry answered " + r.statusCode() + " " + r.body());
            }
        }
        if (ticket != null) {
            entered.incrementAndGet();
            ticketByKey.put(key, ticket);
            tickets.add(site + "|" + ticket + "|" + ev);
        }
    }

    /** Sends an entry, waiting out IN_PROGRESS answers (the same key still running). */
    private HttpResponse<String> entry(String path, String body, String key, String route) {
        for (int attempt = 0; attempt < 200; attempt++) {
            HttpResponse<String> r = post(path, body, key, route);
            if (r == null || r.statusCode() != 409 || !r.body().contains("\"IN_PROGRESS\"")) {
                return r;
            }
            pause();
        }
        problems.add(key + ": entry stayed IN_PROGRESS");
        return null;
    }

    private void payOrQuote(int i, String rec) {
        String ticket = rec.split("\\|")[1];
        if (i % 7 == 0) {
            String key = "pay-" + ticket;
            HttpResponse<String> r = until503Passes("/tickets/" + ticket + "/payments", "{\"kWh\":0}", key,
                    "POST /tickets/{id}/payments");
            if (r == null || r.statusCode() != 200) {
                problems.add(key + ": pay station answered " + (r == null ? "nothing" : r.statusCode() + " " + r.body()));
                return;
            }
            Map<String, Object> m = Json.parseObject(r.body());
            if (!replayed(r)) {
                charged.addAndGet(((Number) m.get("chargedMinor")).longValue());
            }
        } else if (i % 4 == 0) {
            HttpResponse<String> r = get("/tickets/" + ticket + "/quote?kWh=5", "GET /tickets/{id}/quote");
            if (r == null || r.statusCode() != 200) {
                problems.add(ticket + ": quote failed");
            }
        }
    }

    private void exit(int round, int i, String rec) {
        String[] p = rec.split("\\|");
        String site = p[0];
        String ticket = p[1];
        String kWh = Boolean.parseBoolean(p[2]) && i % 2 == 0 ? "12.5" : "0";
        String path = "/sites/" + site + "/exits";
        String key = "ex-" + round + "-" + i;
        if (i % 20 == 3) {
            // the same ticket at two exit gates at once (a cloned ticket, or a confused driver)
            CompletableFuture<Void> a = CompletableFuture.runAsync(() -> exitAt(path, "X1", ticket, kWh, key));
            CompletableFuture<Void> b = CompletableFuture.runAsync(() -> exitAt(path, "X2", ticket, kWh, "other-" + key));
            a.join();
            b.join();
        } else {
            exitAt(path, "X1", ticket, kWh, key);
        }
        if (i % 10 == 1) {
            HttpResponse<String> r = post(path, exitBody("X1", ticket, kWh), key, "POST /sites/{site}/exits");
            if (r == null || r.statusCode() != 200 || !replayed(r)) {
                problems.add(key + ": a resent exit was not answered from the store: "
                        + (r == null ? "nothing" : r.statusCode() + " " + r.body()));
            }
        }
        AtomicInteger n = exitsByTicket.get(ticket);
        if (n == null || n.get() != 1) {
            problems.add(ticket + ": exited " + (n == null ? 0 : n.get()) + " times");
        }
    }

    private static String exitBody(String gate, String ticket, String kWh) {
        return "{\"gateId\":\"" + gate + "\",\"ticketId\":\"" + ticket + "\",\"kWh\":" + kWh + "}";
    }

    private void exitAt(String path, String gate, String ticket, String kWh, String key) {
        String body = exitBody(gate, ticket, kWh);
        for (int attempt = 0; attempt < 400; attempt++) {
            HttpResponse<String> r = post(path, body, key, "POST /sites/{site}/exits");
            if (r == null) {
                return;
            }
            Map<String, Object> m = Json.parseObject(r.body());
            Object err = m.get("error");
            if (r.statusCode() == 200) {
                if (!replayed(r)) {
                    exited.incrementAndGet();
                    exitsByTicket.computeIfAbsent(ticket, t -> new AtomicInteger()).incrementAndGet();
                    charged.addAndGet(((Number) m.get("chargedMinor")).longValue());
                }
                return;
            }
            if (r.statusCode() == 409 && "ALREADY_EXITED".equals(err)) {
                return; // the other gate let the car out
            }
            boolean retry = r.statusCode() == 503 || r.statusCode() == 409
                    && ("PAYMENT_IN_PROGRESS".equals(err) || "IN_PROGRESS".equals(err));
            if (!retry) {
                problems.add(key + ": exit answered " + r.statusCode() + " " + r.body());
                return;
            }
            if (r.statusCode() == 503 && r.headers().firstValue("Retry-After").isEmpty()) {
                problems.add(key + ": 503 without Retry-After");
            }
            pause();
        }
        problems.add(key + ": exit never completed");
    }

    private HttpResponse<String> until503Passes(String path, String body, String key, String route) {
        HttpResponse<String> r = null;
        for (int attempt = 0; attempt < 400; attempt++) {
            r = post(path, body, key, route);
            if (r == null || r.statusCode() != 503) {
                return r;
            }
            pause();
        }
        return r;
    }

    // ------------------------------------------------------------------ checks

    private void checkAudit(Map<String, Object> a) {
        expectZero(a, "doubleAssignedSpots");
        expectZero(a, "doubleCharges");
        expectZero(a, "ticketsExitedTwice");
        expectZero(a, "activeTickets");
        expectZero(a, "occupiedSpots");
        expectZero(a, "deferredMinor");
        long provider = ((Number) a.get("chargedMinor")).longValue();
        if (provider != charged.get()) {
            problems.add("the provider took " + provider + " but the gates and pay stations reported " + charged.get());
        }
        if (entered.get() != exited.get()) {
            problems.add(entered.get() + " tickets issued but " + exited.get() + " exits");
        }
    }

    private void expectZero(Map<String, Object> a, String k) {
        if (((Number) a.get(k)).longValue() != 0) {
            problems.add("audit " + k + " = " + a.get(k));
        }
    }

    private void checkMetricsEventually() throws InterruptedException {
        // the server counts a request just after it sends the response, so give the last few a
        // moment to be counted before calling a mismatch a problem
        List<String> found = List.of();
        for (int attempt = 0; attempt < 40; attempt++) {
            found = checkMetrics();
            if (found.isEmpty()) {
                return;
            }
            Thread.sleep(50);
        }
        problems.addAll(found);
    }

    private List<String> checkMetrics() {
        List<String> out = new ArrayList<>();
        HttpResponse<String> r = send(HttpRequest.newBuilder(URI.create(base + "/metrics")).GET());
        if (r == null || r.statusCode() != 200) {
            out.add("GET /metrics failed");
            return out;
        }
        String text = r.body();
        for (Map.Entry<String, AtomicInteger> e : sentByRoute.entrySet()) {
            double seen = 0;
            for (String line : text.split("\n")) {
                if (line.startsWith("http_requests_total{") && line.contains("route=\"" + e.getKey() + "\"")) {
                    seen += Double.parseDouble(line.substring(line.lastIndexOf(' ') + 1));
                }
            }
            if (seen != e.getValue().get()) {
                out.add("http_requests_total for " + e.getKey() + " is " + seen + ", clients sent " + e.getValue().get());
            }
        }
        if (sum(text, "parking_idempotent_replays_total") != replays.get()) {
            out.add("parking_idempotent_replays_total " + sum(text, "parking_idempotent_replays_total")
                    + " but clients saw " + replays.get() + " replayed answers");
        }
        if (sum(text, "parking_double_charges_total") != 0 || sum(text, "parking_double_assignments_total") != 0) {
            out.add("metrics report double charges or double assignments");
        }
        return out;
    }

    /**
     * @param text Prometheus text
     * @param name metric name
     * @return the sum of every series of that metric
     */
    static double sum(String text, String name) {
        double total = 0;
        for (String line : text.split("\n")) {
            if (line.startsWith(name + "{") || line.startsWith(name + " ")) {
                total += Double.parseDouble(line.substring(line.lastIndexOf(' ') + 1));
            }
        }
        return total;
    }

    // ------------------------------------------------------------------ plumbing

    private boolean replayed(HttpResponse<String> r) {
        return r.headers().firstValue("Idempotent-Replayed").isPresent();
    }

    private HttpResponse<String> post(String path, String body, String key, String route) {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path)).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (key != null) {
            b.header("Idempotency-Key", key);
        }
        return timed(b, route);
    }

    private HttpResponse<String> get(String path, String route) {
        return timed(HttpRequest.newBuilder(URI.create(base + path)).GET(), route);
    }

    private HttpResponse<String> timed(HttpRequest.Builder b, String route) {
        String id = "load-" + requestIds.incrementAndGet();
        sentByRoute.computeIfAbsent(route, k -> new AtomicInteger()).incrementAndGet();
        long s = System.nanoTime();
        HttpResponse<String> r = send(b.header("X-Request-Id", id));
        latencies.add(System.nanoTime() - s);
        if (r != null) {
            String echoed = r.headers().firstValue("X-Request-Id").orElse("");
            if (!echoed.equals(id)) {
                problems.add(id + ": X-Request-Id came back as '" + echoed + "'");
            }
            if (replayed(r)) {
                replays.incrementAndGet();
            }
        }
        return r;
    }

    private HttpResponse<String> send(HttpRequest.Builder b) {
        try {
            return http.send(b.timeout(Duration.ofSeconds(10)).build(), HttpResponse.BodyHandlers.ofString());
        } catch (Exception e) {
            problems.add("request failed: " + e);
            return null;
        }
    }

    private static void pause() {
        try {
            Thread.sleep(2);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static double pct(long[] sorted, double q) {
        if (sorted.length == 0) {
            return 0;
        }
        long v = sorted[Math.max(0, (int) Math.ceil(q * sorted.length) - 1)];
        return Math.round(v / 100_000.0) / 10.0;
    }

    /**
     * Runs once and prints the result.
     *
     * @param args optional cars per round, rounds, clients
     * @throws Exception on failure
     */
    public static void main(String[] args) throws Exception {
        int cars = args.length > 0 ? Integer.parseInt(args[0]) : 520;
        int rounds = args.length > 1 ? Integer.parseInt(args[1]) : 2;
        int clients = args.length > 2 ? Integer.parseInt(args[2]) : 16;
        Result r = run(cars, rounds, clients);
        System.out.println(r.summary());
        r.problems().stream().limit(20).forEach(p -> System.out.println("  problem: " + p));
        if (!r.problems().isEmpty()) {
            System.exit(1);
        }
    }
}
