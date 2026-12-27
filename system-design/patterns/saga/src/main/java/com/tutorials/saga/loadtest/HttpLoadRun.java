package com.tutorials.saga.loadtest;

import com.tutorials.saga.SagaApplication;
import com.tutorials.saga.core.SagaConfig;
import com.tutorials.saga.core.SagaState;
import com.tutorials.saga.http.Json;
import com.tutorials.saga.metrics.LatencyHistogram;
import com.tutorials.saga.orchestration.SagaRecord;
import com.tutorials.saga.system.ConsistencyReport;
import com.tutorials.saga.system.SagaSystem;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * A short load run against the real HTTP server on a free port, with the bus dropping 1%
 * and duplicating 2% of deliveries and every participant failing 1% of calls. N client
 * threads send new orders (60%, alternating orchestration and choreography, one in twelve
 * with a card that is declined), retries of their last order with the same body (15%, as
 * a client does after a lost response) and reads of the saga (25%).
 *
 * <p>Speed depends on the machine and is only printed. Correctness is checked: no errors;
 * a retry returns the same saga; once the system drains every saga has ended; no saga is
 * inconsistent; stock is conserved; and {@code /metrics} agrees with the client's counts.
 *
 * @author Animesh Kumar Dubey
 */
public final class HttpLoadRun {

    /**
     * Outcome of a run.
     *
     * @param requests       requests sent (final checks excluded)
     * @param orders         new orders
     * @param retries        retried orders (same order id and body)
     * @param reads          reads of a saga
     * @param errors         unexpected answers or exceptions
     * @param seconds        wall-clock duration
     * @param requestsPerSec requests per second
     * @param p50Ms          median latency seen by the clients
     * @param p95Ms          95th percentile
     * @param p99Ms          99th percentile
     * @param completed      sagas completed
     * @param compensated    sagas compensated
     * @param inconsistent   sagas whose effects disagree with their outcome
     * @param problems       failed correctness checks (empty when all is well)
     */
    public record Result(int requests, int orders, int retries, int reads, int errors, double seconds,
                         double requestsPerSec, double p50Ms, double p95Ms, double p99Ms, int completed,
                         int compensated, int inconsistent, List<String> problems) {
    }

    private HttpLoadRun() {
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
        SagaConfig cfg = SagaApplication.demoConfig();
        cfg.drop = 0.01;
        cfg.duplicate = 0.02;
        cfg.inventoryTransient = 0.01;
        cfg.paymentTransient = 0.01;
        cfg.shippingTransient = 0.01;
        SagaApplication.Running app = SagaApplication.start(0, cfg, line -> { });
        SagaSystem system = app.system();
        String base = "http://127.0.0.1:" + app.server().port();
        HttpClient http = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY)
                .connectTimeout(Duration.ofSeconds(5)).build();
        ExecutorService pool = Executors.newFixedThreadPool(clients);
        LatencyHistogram latency = new LatencyHistogram(requests + 16);
        Set<String> placed = ConcurrentHashMap.newKeySet();
        AtomicInteger orders = new AtomicInteger();
        AtomicInteger retries = new AtomicInteger();
        AtomicInteger reads = new AtomicInteger();
        AtomicInteger created = new AtomicInteger();
        AtomicInteger errors = new AtomicInteger();
        AtomicReference<String> firstError = new AtomicReference<>();
        List<String> problems = new ArrayList<>();
        try {
            long start = System.nanoTime();
            List<Future<?>> futures = new ArrayList<>();
            for (int c = 0; c < clients; c++) {
                int client = c;
                int share = requests / clients + (c < requests % clients ? 1 : 0);
                futures.add(pool.submit(() -> {
                    String last = null;
                    String lastBody = null;
                    String lastSaga = null;
                    for (int i = 0; i < share; i++) {
                        int kind = i % 20; // 0-11 new order, 12-14 retry, 15-19 read
                        long t0 = System.nanoTime();
                        try {
                            if (kind <= 11 || last == null) {
                                String orderId = "c" + client + "-" + i;
                                String mode = (i % 2 == 0) ? "orchestration" : "choreography";
                                String card = (i % 10 == 3) ? "tok_decline" : "tok_ok";
                                String body = "{\"orderId\":\"" + orderId + "\",\"sku\":\"sku-"
                                        + (1 + Math.floorMod(client * 7 + i, 20)) + "\",\"qty\":"
                                        + (1 + i % 3) + ",\"amountMinor\":" + (500 + Math.floorMod(client * 977L
                                        + i * 131L, 9_500)) + ",\"card\":\"" + card + "\",\"mode\":\"" + mode + "\"}";
                                HttpResponse<String> r = send(http, "POST", base + "/orders", body);
                                orders.incrementAndGet();
                                if (r.statusCode() != 201 && r.statusCode() != 202) {
                                    fail(errors, firstError, "order HTTP " + r.statusCode() + " " + r.body());
                                } else {
                                    created.incrementAndGet();
                                    placed.add(orderId);
                                    last = orderId;
                                    lastBody = body;
                                    lastSaga = (String) Json.parseObject(r.body()).get("sagaId");
                                }
                            } else if (kind <= 14) {
                                HttpResponse<String> r = send(http, "POST", base + "/orders", lastBody);
                                retries.incrementAndGet();
                                if (r.statusCode() != 200) {
                                    fail(errors, firstError, "retry HTTP " + r.statusCode() + " " + r.body());
                                } else if (!lastSaga.equals(Json.parseObject(r.body()).get("sagaId"))) {
                                    fail(errors, firstError, "retry of " + last + " started another saga");
                                }
                            } else {
                                HttpResponse<String> r = send(http, "GET", base + "/sagas/" + lastSaga, null);
                                reads.incrementAndGet();
                                if (r.statusCode() != 200) {
                                    fail(errors, firstError, "read HTTP " + r.statusCode() + " " + r.body());
                                }
                            }
                        } catch (Exception e) {
                            fail(errors, firstError, e.toString());
                        }
                        latency.record((System.nanoTime() - t0) / 1000);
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
            ConsistencyReport report = drain(base, http, system, problems);
            checkMetrics(base, http, placed.size(), created.get(), retries.get(), problems);
            int total = orders.get() + retries.get() + reads.get();
            return new Result(total, orders.get(), retries.get(), reads.get(), errors.get(), seconds, total / seconds,
                    latency.percentileMicros(0.50) / 1000.0, latency.percentileMicros(0.95) / 1000.0,
                    latency.percentileMicros(0.99) / 1000.0, report.completed(), report.compensated(),
                    report.inconsistent(), problems);
        } finally {
            pool.shutdownNow();
            app.stop();
        }
    }

    /** Waits (up to 20 s) for every saga to end, then checks consistency over HTTP and in process. */
    private static ConsistencyReport drain(String base, HttpClient http, SagaSystem system, List<String> problems)
            throws Exception {
        long deadline = System.nanoTime() + 20_000_000_000L;
        Map<String, Object> c = Json.parseObject(send(http, "GET", base + "/consistency", null).body());
        while (((Number) c.get("open")).intValue() > 0 && System.nanoTime() < deadline) {
            Thread.sleep(50);
            c = Json.parseObject(send(http, "GET", base + "/consistency", null).body());
        }
        if (((Number) c.get("open")).intValue() > 0) {
            problems.add(c.get("open") + " sagas still open after 20 s");
        }
        if (((Number) c.get("inconsistent")).intValue() != 0) {
            problems.add(c.get("inconsistent") + " inconsistent sagas, e.g. " + c.get("examples"));
        }
        if (((Number) c.get("stockImbalance")).longValue() != 0) {
            problems.add("stock imbalance " + c.get("stockImbalance"));
        }
        ConsistencyReport report;
        synchronized (system) {
            report = system.check();
            for (SagaRecord r : system.allSagas()) {
                if (r.state == SagaState.FAILED) {
                    problems.add(r.sagaId + " FAILED: " + r.reason);
                    break;
                }
            }
        }
        return report;
    }

    private static void checkMetrics(String base, HttpClient http, int placed, int created, int retries,
                                     List<String> problems) throws Exception {
        String scrape = send(http, "GET", base + "/metrics", null).body();
        long started = sum(scrape, "saga_started_total{");
        long ended = sum(scrape, "saga_ended_total{");
        long posts = sum(scrape, "saga_http_requests_total{route=\"POST /orders\",status=\"20");
        if (started != placed) {
            problems.add("/metrics saga_started_total " + started + ", client placed " + placed);
        }
        if (ended != placed) {
            problems.add("/metrics saga_ended_total " + ended + ", client placed " + placed);
        }
        if (posts != created + retries) {
            problems.add("/metrics POST /orders 2xx " + posts + ", client saw " + (created + retries));
        }
        if (!scrape.contains("saga_inconsistent 0\n")) {
            problems.add("/metrics does not report saga_inconsistent 0");
        }
    }

    private static long sum(String scrape, String prefix) {
        long total = 0;
        for (String line : scrape.split("\n")) {
            if (line.startsWith(prefix)) {
                total += (long) Double.parseDouble(line.substring(line.lastIndexOf(' ') + 1));
            }
        }
        return total;
    }

    private static void fail(AtomicInteger errors, AtomicReference<String> first, String what) {
        errors.incrementAndGet();
        first.compareAndSet(null, what);
    }

    private static HttpResponse<String> send(HttpClient http, String method, String url, String body)
            throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(15));
        b.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }
}
