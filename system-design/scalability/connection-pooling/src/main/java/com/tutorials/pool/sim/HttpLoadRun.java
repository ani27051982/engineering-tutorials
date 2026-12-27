// Author: Animesh Kumar Dubey
package com.tutorials.pool.sim;

import com.tutorials.pool.PoolApplication;
import com.tutorials.pool.core.Stats;
import com.tutorials.pool.http.Json;
import com.tutorials.pool.pool.ConnectionPool;
import com.tutorials.pool.system.PoolSystem;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A short load run against the real HTTP server on a free port. N client threads, each with
 * its own users, repeat: place an order ({@code POST /orders}), then read the user's orders
 * with read-your-writes ({@code GET /orders/{user}}); one cycle in 20 also runs a report.
 *
 * <p>Speed depends on the machine and is only printed. Correctness is checked: no errors;
 * every read after a write sees that write (read-your-writes holds, nothing stale); the
 * request counts in {@code /metrics} match what the clients sent; no pool opened more
 * connections than its size or timed out; no leak was suspected.
 *
 * @author Animesh Kumar Dubey
 */
public final class HttpLoadRun {

    /**
     * Outcome of a run.
     *
     * @param requests       requests sent (final checks excluded)
     * @param writes         orders placed
     * @param reads          reads of a user's orders
     * @param replicaReads   reads served by a replica
     * @param reports        reports
     * @param errors         unexpected answers or exceptions
     * @param seconds        wall-clock duration
     * @param requestsPerSec requests per second
     * @param p50Ms          median latency seen by the clients
     * @param p95Ms          95th percentile
     * @param p99Ms          99th percentile
     * @param created        connections opened by all pools
     * @param problems       failed correctness checks (empty when all is well)
     */
    public record Result(int requests, int writes, int reads, int replicaReads, int reports, int errors,
                         double seconds, double requestsPerSec, double p50Ms, double p95Ms, double p99Ms,
                         long created, List<String> problems) {
    }

    private HttpLoadRun() {
    }

    /**
     * Runs the load.
     *
     * @param clients  concurrent client threads
     * @param requests total requests (about)
     * @return the outcome
     * @throws Exception if the server cannot start
     */
    public static Result run(int clients, int requests) throws Exception {
        PoolSystem.Settings settings = new PoolSystem.Settings();
        settings.reportIoMicros = 5_000; // keep reports short so the run stays quick
        PoolApplication.Running app = PoolApplication.start(0, settings, line -> { });
        try {
            return drive(app, clients, requests);
        } finally {
            app.stop();
        }
    }

    private static Result drive(PoolApplication.Running app, int clients, int requests) throws Exception {
        String base = "http://127.0.0.1:" + app.server().port();
        HttpClient http = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).connectTimeout(Duration.ofSeconds(5)).build();
        AtomicInteger writes = new AtomicInteger();
        AtomicInteger reads = new AtomicInteger();
        AtomicInteger replicaReads = new AtomicInteger();
        AtomicInteger reports = new AtomicInteger();
        AtomicInteger errors = new AtomicInteger();
        ConcurrentLinkedQueue<String> problems = new ConcurrentLinkedQueue<>();
        ConcurrentLinkedQueue<Long> latencies = new ConcurrentLinkedQueue<>();
        int cyclesPerClient = Math.max(1, requests / clients / 2);
        ExecutorService pool = Executors.newFixedThreadPool(clients);
        long t0 = System.nanoTime();
        List<Future<?>> futures = new ArrayList<>();
        for (int c = 0; c < clients; c++) {
            int client = c;
            futures.add(pool.submit(() -> {
                for (int i = 0; i < cyclesPerClient; i++) {
                    String user = "c" + client + "-u" + (i % 10);
                    String item = "item-" + client + "-" + i;
                    try {
                        HttpResponse<String> w = timed(http, latencies, HttpRequest.newBuilder(URI.create(base + "/orders"))
                                .POST(HttpRequest.BodyPublishers.ofString(
                                        "{\"user\":\"" + user + "\",\"item\":\"" + item + "\"}")).build());
                        writes.incrementAndGet();
                        if (w.statusCode() != 201) {
                            errors.incrementAndGet();
                            note(problems, "POST /orders answered " + w.statusCode() + ": " + w.body());
                            continue;
                        }
                        HttpResponse<String> r = timed(http, latencies,
                                HttpRequest.newBuilder(URI.create(base + "/orders/" + user)).GET().build());
                        reads.incrementAndGet();
                        if (r.statusCode() != 200) {
                            errors.incrementAndGet();
                            note(problems, "GET /orders answered " + r.statusCode() + ": " + r.body());
                            continue;
                        }
                        Map<String, Object> v = Json.parseObject(r.body());
                        if ("replica".equals(v.get("servedBy"))) {
                            replicaReads.incrementAndGet();
                        }
                        if (!(v.get("rows") instanceof List<?> rows) || !rows.contains(item)
                                || Boolean.TRUE.equals(v.get("stale"))) {
                            errors.incrementAndGet();
                            note(problems, "read-your-writes broken: " + user + " did not see " + item);
                        }
                        if (i % 20 == 19) {
                            HttpResponse<String> rep = timed(http, latencies,
                                    HttpRequest.newBuilder(URI.create(base + "/reports")).GET().build());
                            reports.incrementAndGet();
                            if (rep.statusCode() != 200) {
                                errors.incrementAndGet();
                                note(problems, "GET /reports answered " + rep.statusCode() + ": " + rep.body());
                            }
                        }
                    } catch (Exception e) {
                        errors.incrementAndGet();
                        note(problems, "client error: " + e);
                    }
                }
            }));
        }
        for (Future<?> f : futures) {
            f.get();
        }
        pool.shutdown();
        double seconds = (System.nanoTime() - t0) / 1e9;
        int sent = writes.get() + reads.get() + reports.get();

        // The server counts a request just after its answer went out, so the last ones may be missing at first.
        List<String> miscounted;
        long until = System.nanoTime() + 5_000_000_000L;
        do {
            miscounted = new ArrayList<>();
            String metrics = http.send(HttpRequest.newBuilder(URI.create(base + "/metrics")).GET().build(),
                    HttpResponse.BodyHandlers.ofString()).body();
            check(miscounted, metrics, "http_requests_total{route=\"POST /orders\",status=\"201\"}", writes.get());
            check(miscounted, metrics, "http_requests_total{route=\"GET /orders/{user}\",status=\"200\"}", reads.get());
            if (reports.get() > 0) {
                check(miscounted, metrics, "http_requests_total{route=\"GET /reports\",status=\"200\"}", reports.get());
            }
        } while (!miscounted.isEmpty() && System.nanoTime() < until);
        miscounted.forEach(m -> note(problems, m));
        long created = 0;
        synchronized (app.system()) {
            for (ConnectionPool p : app.system().pools()) {
                created += p.created();
                if (p.created() > p.maxSize()) {
                    note(problems, p.name() + " opened " + p.created() + " connections for a pool of " + p.maxSize());
                }
                if (p.timeouts() > 0 || p.leaks() > 0) {
                    note(problems, p.name() + ": " + p.timeouts() + " acquire timeouts, " + p.leaks() + " leaks");
                }
            }
        }
        List<Long> all = new ArrayList<>(latencies);
        Stats.Samples lat = new Stats.Samples();
        all.forEach(lat::add);
        return new Result(sent, writes.get(), reads.get(), replicaReads.get(), reports.get(), errors.get(), seconds,
                sent / seconds, lat.ms(0.50), lat.ms(0.95), lat.ms(0.99), created, List.copyOf(problems));
    }

    private static HttpResponse<String> timed(HttpClient http, ConcurrentLinkedQueue<Long> latencies,
                                              HttpRequest req) throws Exception {
        long t = System.nanoTime();
        HttpResponse<String> r = http.send(req, HttpResponse.BodyHandlers.ofString());
        latencies.add((System.nanoTime() - t) / 1000);
        return r;
    }

    private static void note(ConcurrentLinkedQueue<String> problems, String p) {
        if (problems.size() < 20) {
            problems.add(p);
        }
    }

    private static void check(List<String> miscounted, String metrics, String series, long expected) {
        for (String line : metrics.split("\n")) {
            if (line.startsWith(series + " ")) {
                long got = (long) Double.parseDouble(line.substring(series.length() + 1));
                if (got != expected) {
                    miscounted.add(series + " is " + got + ", the clients counted " + expected);
                }
                return;
            }
        }
        miscounted.add(series + " is missing from /metrics");
    }
}
