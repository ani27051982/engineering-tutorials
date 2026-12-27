package com.tutorials.ridesharing.loadtest;

import com.tutorials.ridesharing.RideService;
import com.tutorials.ridesharing.http.Json;
import com.tutorials.ridesharing.http.RideHttpServer;
import com.tutorials.ridesharing.metrics.LatencyHistogram;
import com.tutorials.ridesharing.metrics.Metrics;
import com.tutorials.ridesharing.trip.Trip;
import com.tutorials.ridesharing.trip.TripStatus;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * A short load run against the real HTTP server of the ride service on a free port. N
 * client threads mix driver location pings (60%), nearby searches (15%), trip requests
 * (5%, each sent twice with the same {@code Idempotency-Key}, as a client retry would) and
 * trip actions (arrive, start, complete) or surge reads (20%) over a few hundred drivers in
 * central Berlin.
 *
 * <p>Speed depends on the machine and is only printed. Correctness is checked: no errors,
 * every retried request got the same trip back, no driver was ever on two active trips (a
 * client-side claim table while it runs, and the service's own trips at the end), and the
 * server's {@code /metrics} counters agree with the client's counts.
 *
 * @author Animesh Kumar Dubey
 */
public final class HttpLoadRun {

    /** Drivers used by the run. */
    static final int DRIVERS = 400;

    private static final double LAT = 52.52;
    private static final double LON = 13.405;
    private static final Set<TripStatus> ACTIVE = EnumSet.of(TripStatus.MATCHED, TripStatus.ARRIVED,
            TripStatus.IN_PROGRESS);

    /**
     * Outcome of a run.
     *
     * @param requests       requests sent (setup and final checks excluded)
     * @param pings          location pings
     * @param tripRequests   trip requests that created a trip
     * @param replays        retries answered from the idempotency key
     * @param completed      trips driven to COMPLETED
     * @param errors         unexpected answers or exceptions
     * @param seconds        wall-clock duration
     * @param requestsPerSec requests per second
     * @param p50Ms          median latency seen by the clients
     * @param p95Ms          95th percentile
     * @param p99Ms          99th percentile
     * @param problems       failed correctness checks (empty when all is well)
     */
    public record Result(int requests, int pings, int tripRequests, int replays, int completed, int errors,
                         double seconds, double requestsPerSec, double p50Ms, double p95Ms, double p99Ms,
                         List<String> problems) {
    }

    private HttpLoadRun() {
    }

    /**
     * Runs the load.
     *
     * @param clients  concurrent client threads
     * @param requests requests to plan (the retry of each trip request comes on top)
     * @return the outcome
     * @throws Exception if the server cannot start
     */
    public static Result run(int clients, int requests) throws Exception {
        RideService rides = new RideService(Clock.systemUTC());
        RideHttpServer server = new RideHttpServer(0, rides, new Metrics(), line -> { }, Clock.systemUTC());
        server.start();
        String base = "http://127.0.0.1:" + server.port();
        HttpClient http = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY)
                .connectTimeout(Duration.ofSeconds(5)).build();
        ExecutorService pool = Executors.newFixedThreadPool(clients);
        LatencyHistogram latency = new LatencyHistogram(requests + 64);
        AtomicInteger sent = new AtomicInteger();
        AtomicInteger pings = new AtomicInteger();
        AtomicInteger created = new AtomicInteger();
        AtomicInteger matched = new AtomicInteger();
        AtomicInteger replays = new AtomicInteger();
        AtomicInteger completed = new AtomicInteger();
        AtomicInteger errors = new AtomicInteger();
        AtomicInteger doubleClaims = new AtomicInteger();
        AtomicReference<String> firstError = new AtomicReference<>();
        // driver -> trip, claimed when a match comes back, given up just BEFORE "complete" is
        // sent (the server cannot re-match the driver until it has processed that complete).
        Map<String, String> claims = new ConcurrentHashMap<>();
        List<String> problems = new ArrayList<>();
        try {
            for (int d = 0; d < DRIVERS; d++) {
                call(http, "PUT", base + "/drivers/d-" + d + "/location", location(d, 0));
            }
            long start = System.nanoTime();
            List<Future<?>> futures = new ArrayList<>();
            for (int c = 0; c < clients; c++) {
                int client = c;
                int share = requests / clients + (c < requests % clients ? 1 : 0);
                futures.add(pool.submit(() -> {
                    String trip = null;
                    String driver = null;
                    int stage = 0; // 0 matched, 1 arrived, 2 started
                    int i = 0;
                    while (i < share) {
                        int kind = i % 10;
                        long t0 = System.nanoTime();
                        try {
                            if (kind < 6) {
                                // Drivers are spread over the clients; each pings its own share.
                                int d = Math.floorMod(client + clients * (i * 7 + client), DRIVERS);
                                HttpResponse<String> r = send(http, "PUT", base + "/drivers/d-" + d + "/location",
                                        location(d, i), null);
                                pings.incrementAndGet();
                                expect(r, 200, errors, firstError);
                            } else if (kind == 6 || (kind == 7 && trip != null)) {
                                HttpResponse<String> r = send(http, "GET", base + "/drivers/nearby?lat="
                                        + (LAT + offset(client, i) / 111_000.0) + "&lon=" + LON + "&k=5", null, null);
                                expect(r, 200, errors, firstError);
                            } else if (kind == 7) {
                                String key = "ride-" + client + "-" + i;
                                String body = "{\"riderId\":\"r-" + client + "\",\"pickup\":{\"lat\":"
                                        + (LAT + offset(client, i) / 111_000.0) + ",\"lon\":"
                                        + (LON + offset(i, client) / 68_000.0) + "},\"dropoff\":{\"lat\":"
                                        + (LAT + 0.02) + ",\"lon\":" + (LON - 0.03) + "}}";
                                HttpResponse<String> first = send(http, "POST", base + "/trips", body, key);
                                if (expect(first, 201, errors, firstError)) {
                                    created.incrementAndGet();
                                    Map<String, Object> t = Json.parseObject(first.body());
                                    // The client "times out" and retries with the same key.
                                    HttpResponse<String> retry = send(http, "POST", base + "/trips", body, key);
                                    sent.incrementAndGet();
                                    if (expect(retry, 200, errors, firstError)) {
                                        replays.incrementAndGet();
                                        if (!t.get("tripId").equals(Json.parseObject(retry.body()).get("tripId"))) {
                                            fail(errors, firstError, "retry with key " + key + " got another trip");
                                        }
                                    }
                                    if (t.get("driverId") instanceof String d) {
                                        matched.incrementAndGet();
                                        String other = claims.putIfAbsent(d, (String) t.get("tripId"));
                                        if (other != null) {
                                            doubleClaims.incrementAndGet();
                                        }
                                        trip = (String) t.get("tripId");
                                        driver = d;
                                        stage = 0;
                                    }
                                }
                            } else if (trip != null) {
                                String action = stage == 0 ? "arrive" : stage == 1 ? "start" : "complete";
                                if (action.equals("complete")) {
                                    claims.remove(driver, trip);
                                }
                                HttpResponse<String> r = send(http, "POST", base + "/trips/" + trip + "/" + action,
                                        "{\"driverId\":\"" + driver + "\"}", null);
                                if (expect(r, 200, errors, firstError) && action.equals("complete")) {
                                    completed.incrementAndGet();
                                    trip = null;
                                    driver = null;
                                }
                                stage++;
                            } else {
                                HttpResponse<String> r = send(http, "GET", base + "/surge/u33db", null, null);
                                expect(r, 200, errors, firstError);
                            }
                        } catch (Exception e) {
                            fail(errors, firstError, e.toString());
                        }
                        latency.record((System.nanoTime() - t0) / 1000);
                        sent.incrementAndGet();
                        i++;
                    }
                    return null;
                }));
            }
            for (Future<?> f : futures) {
                f.get();
            }
            double seconds = (System.nanoTime() - start) / 1e9;
            if (errors.get() > 0) {
                problems.add(errors.get() + " requests failed (first: " + firstError.get() + ")");
            }
            if (doubleClaims.get() > 0) {
                problems.add(doubleClaims.get() + " matches handed a driver who was already on another trip");
            }
            Map<String, Integer> activePerDriver = new HashMap<>();
            for (Trip t : rides.trips().values()) {
                if (ACTIVE.contains(t.status()) && t.driverId() != null) {
                    activePerDriver.merge(t.driverId(), 1, Integer::sum);
                }
            }
            activePerDriver.forEach((d, n) -> {
                if (n > 1) {
                    problems.add(d + " is on " + n + " active trips");
                }
            });
            if (rides.trips().size() != created.get()) {
                problems.add("the service holds " + rides.trips().size() + " trips, clients created "
                        + created.get() + " (a retry created a duplicate?)");
            }
            String scrape = send(http, "GET", base + "/metrics", null, null).body();
            for (String line : List.of(
                    "rides_location_pings_total " + (DRIVERS + pings.get()),
                    "rides_trip_requests_total{result=\"replay\"} " + replays.get(),
                    "rides_trip_requests_total{result=\"matched\"} " + matched.get(),
                    "rides_trip_actions_total{action=\"complete\"} " + completed.get())) {
                if (!scrape.contains(line + "\n")) {
                    problems.add("/metrics does not report " + line);
                }
            }
            return new Result(sent.get(), pings.get(), created.get(), replays.get(), completed.get(), errors.get(),
                    seconds, sent.get() / seconds, latency.percentileMicros(0.50) / 1000.0,
                    latency.percentileMicros(0.95) / 1000.0, latency.percentileMicros(0.99) / 1000.0, problems);
        } finally {
            pool.shutdownNow();
            server.stop();
        }
    }

    /** Deterministic spread of drivers over about 6 x 6 km, drifting a little per ping. */
    private static String location(int driver, int step) {
        double north = Math.floorMod(driver * 7_919L + step * 13L, 6_000) - 3_000;
        double east = Math.floorMod(driver * 104_729L + step * 29L, 6_000) - 3_000;
        return String.format(Locale.ROOT, "{\"lat\":%.6f,\"lon\":%.6f}", LAT + north / 111_000.0,
                LON + east / 68_000.0);
    }

    private static double offset(int a, int b) {
        return Math.floorMod(a * 977L + b * 131L, 4_000) - 2_000;
    }

    private static boolean expect(HttpResponse<String> r, int status, AtomicInteger errors,
                                  AtomicReference<String> first) {
        if (r.statusCode() == status) {
            return true;
        }
        fail(errors, first, "expected HTTP " + status + ", got " + r.statusCode() + " " + r.body());
        return false;
    }

    private static void fail(AtomicInteger errors, AtomicReference<String> first, String what) {
        errors.incrementAndGet();
        first.compareAndSet(null, what);
    }

    private static void call(HttpClient http, String method, String url, String body) throws Exception {
        HttpResponse<String> r = send(http, method, url, body, null);
        if (r.statusCode() / 100 != 2) {
            throw new IllegalStateException(method + " " + url + " -> " + r.statusCode() + " " + r.body());
        }
    }

    private static HttpResponse<String> send(HttpClient http, String method, String url, String body,
                                             String idempotencyKey) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(15));
        if (idempotencyKey != null) {
            b.header("Idempotency-Key", idempotencyKey);
        }
        if (body != null) {
            b.header("Content-Type", "application/json");
        }
        b.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }
}
