package com.tutorials.outbox.loadtest;

import com.tutorials.outbox.OutboxService;
import com.tutorials.outbox.http.OutboxHttpServer;
import com.tutorials.outbox.metrics.LatencyHistogram;
import com.tutorials.outbox.metrics.Metrics;
import com.tutorials.outbox.support.TimeSource;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * A short load run against the real HTTP service on a free port, with the relays and the
 * consumer running in the background: N client threads create orders (60%), pay them (20%)
 * and read them back (20%). Speed depends on the machine and is only printed; correctness
 * is checked: no errors, then (after the relays drain) every event was published, applied
 * downstream exactly once and in order, and {@code /metrics} agrees with the clients.
 *
 * @author Animesh Kumar Dubey
 */
public final class HttpLoadRun {

    /**
     * Outcome of a run.
     *
     * @param requests       requests sent
     * @param creates        POST /orders
     * @param updates        POST /orders/{id}/status
     * @param reads          GET /orders/{id}
     * @param errors         unexpected status codes or exceptions
     * @param events         events the writes produced
     * @param seconds        wall-clock duration of the requests
     * @param requestsPerSec requests per second
     * @param p50Ms          median latency seen by the clients
     * @param p95Ms          95th percentile
     * @param p99Ms          99th percentile
     * @param drainSeconds   time after the last request until every event was applied
     * @param problems       failed correctness checks (empty when all is well)
     */
    public record Result(int requests, int creates, int updates, int reads, int errors, long events, double seconds,
                         double requestsPerSec, double p50Ms, double p95Ms, double p99Ms, double drainSeconds,
                         List<String> problems) {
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
        Metrics metrics = new Metrics();
        OutboxService service = new OutboxService(OutboxService.Settings.defaults(), TimeSource.system(), metrics,
                line -> { });
        OutboxHttpServer server = new OutboxHttpServer(0, service, metrics, line -> { });
        service.start(5);
        server.start();
        String base = "http://127.0.0.1:" + server.port();
        HttpClient http = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY)
                .connectTimeout(Duration.ofSeconds(5)).build();
        ExecutorService pool = Executors.newFixedThreadPool(clients);
        LatencyHistogram latency = new LatencyHistogram(requests + 16);
        AtomicInteger creates = new AtomicInteger();
        AtomicInteger updates = new AtomicInteger();
        AtomicInteger reads = new AtomicInteger();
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
                    int created = 0;
                    for (int i = 0; i < share; i++) {
                        int kind = i % 5;
                        long t0 = System.nanoTime();
                        int status;
                        int expected;
                        try {
                            if (kind <= 2 || created == 0) {
                                created++;
                                expected = 201;
                                status = call(http, "POST", base + "/orders", "{\"orderId\":\"c" + client + "-o"
                                        + created + "\",\"customerId\":\"cust-" + client + "\",\"amountCents\":"
                                        + (100 + i) + "}");
                                creates.incrementAndGet();
                            } else if (kind == 3) {
                                expected = 200;
                                status = call(http, "POST", base + "/orders/c" + client + "-o" + created + "/status",
                                        "{\"status\":\"PAID\"}");
                                updates.incrementAndGet();
                            } else {
                                expected = 200;
                                status = call(http, "GET", base + "/orders/c" + client + "-o" + created, null);
                                reads.incrementAndGet();
                            }
                        } catch (Exception e) {
                            status = -1;
                            expected = 0;
                            firstError.compareAndSet(null, e.toString());
                        }
                        latency.record((System.nanoTime() - t0) / 1000);
                        if (status != expected) {
                            firstError.compareAndSet(null, "HTTP " + status + " (expected " + expected + ")");
                            errors.incrementAndGet();
                        }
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
            long events = creates.get() + updates.get();
            long drainStart = System.nanoTime();
            long deadline = drainStart + 30_000_000_000L;
            while (service.consumer().handledCount() < events && System.nanoTime() < deadline) {
                Thread.sleep(5);
            }
            double drain = (System.nanoTime() - drainStart) / 1e9;
            if (service.consumer().handledCount() != events) {
                problems.add("wrote " + events + " events but the consumer handled "
                        + service.consumer().handledCount());
            }
            if (service.broker().distinctEvents() != events) {
                problems.add("the broker holds " + service.broker().distinctEvents() + " distinct events, expected "
                        + events);
            }
            if (service.consumer().duplicateApplies() != 0 || service.consumer().outOfOrderApplies() != 0) {
                problems.add("duplicate or out-of-order applies: " + service.consumer().stats());
            }
            String scrape = call(http, base + "/metrics");
            String expected = "outbox_orders_total{result=\"created\"} " + creates.get();
            if (!scrape.contains(expected + "\n")) {
                problems.add("/metrics does not report " + expected);
            }
            int total = creates.get() + updates.get() + reads.get();
            return new Result(total, creates.get(), updates.get(), reads.get(), errors.get(), events, seconds,
                    total / seconds, latency.percentileMicros(0.50) / 1000.0,
                    latency.percentileMicros(0.95) / 1000.0, latency.percentileMicros(0.99) / 1000.0, drain,
                    problems);
        } finally {
            pool.shutdownNow();
            server.stop();
            service.stop();
        }
    }

    private static int call(HttpClient http, String method, String url, String body) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(10));
        b.header("Content-Type", "application/json");
        b.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString()).statusCode();
    }

    private static String call(HttpClient http, String url) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(10)).build(),
                HttpResponse.BodyHandlers.ofString()).body();
    }
}
