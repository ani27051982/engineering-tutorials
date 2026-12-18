package com.tutorials.architectures.sim;

import com.tutorials.architectures.app.Seed;
import com.tutorials.architectures.app.Shop;
import com.tutorials.architectures.http.Json;
import com.tutorials.architectures.http.ShopHttpServer;
import com.tutorials.architectures.metrics.LatencyHistogram;
import com.tutorials.architectures.metrics.Metrics;
import com.tutorials.architectures.micro.MicroservicesApp;
import com.tutorials.architectures.monolith.MonolithApp;
import com.tutorials.architectures.support.TimeSource;
import com.tutorials.architectures.tracing.Tracer;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * A short load run against the real HTTP API on a free port, with both deployments behind
 * it: the monolith (in-process modules) and the microservices (five more HTTP servers on free
 * ports, talking HTTP to each other). Each of N client threads repeats a shopping session of
 * five requests (two product reads, one add to cart, one cart read, one checkout), on
 * alternating modes. Speed depends on the machine and is only printed; correctness is checked:
 * every request answers as expected, every checkout is confirmed, the stock each mode sold
 * equals the units its customers bought (no lost or double reservations under concurrency),
 * and {@code /metrics} agrees with the clients.
 *
 * @author Animesh Kumar Dubey
 */
public final class HttpLoadRun {

    /**
     * Outcome of a run.
     *
     * @param requests       requests sent
     * @param checkouts      checkouts sent, per mode
     * @param errors         unexpected answers or exceptions
     * @param seconds        wall-clock duration
     * @param requestsPerSec requests per second
     * @param p50Ms          latency p50 over every request
     * @param p95Ms          p95
     * @param p99Ms          p99
     * @param checkoutP50Ms  checkout p50 per mode
     * @param checkoutP99Ms  checkout p99 per mode
     * @param problems       failed correctness checks (empty when all is well)
     */
    public record Result(int requests, Map<String, Integer> checkouts, int errors, double seconds,
                         double requestsPerSec, double p50Ms, double p95Ms, double p99Ms,
                         Map<String, Double> checkoutP50Ms, Map<String, Double> checkoutP99Ms, List<String> problems) {
    }

    static final List<String> MODES = List.of("monolith", "microservices");
    static final int PRODUCTS = 50;
    static final int STOCK = 1_000_000;

    private HttpLoadRun() {
    }

    /**
     * Runs the load.
     *
     * @param clients  concurrent client threads
     * @param requests total requests (rounded to whole sessions of five)
     * @return the outcome
     * @throws Exception if the servers cannot start
     */
    public static Result run(int clients, int requests) throws Exception {
        Metrics metrics = new Metrics();
        TimeSource clock = TimeSource.system();
        Tracer tracer = new Tracer(clock, 11);
        MonolithApp monolith = new MonolithApp(PRODUCTS, STOCK);
        MicroservicesApp.Config cfg = MicroservicesApp.Config.defaults();
        MicroservicesApp micro = new MicroservicesApp(new MicroservicesApp.Config(cfg.instances(), cfg.threads(),
                cfg.rpc(), cfg.ttlMicros(), cfg.saga(), PRODUCTS, STOCK, cfg.heartbeats()), clock, metrics, tracer,
                line -> { });
        Map<String, Shop> shops = new LinkedHashMap<>();
        shops.put("monolith", monolith);
        shops.put("microservices", micro);
        ShopHttpServer server = new ShopHttpServer(0, shops, "monolith", metrics, tracer, line -> { });
        server.start();
        String base = "http://127.0.0.1:" + server.port();
        HttpClient http = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY)
                .connectTimeout(Duration.ofSeconds(5)).build();
        ExecutorService pool = Executors.newFixedThreadPool(clients);
        LatencyHistogram all = new LatencyHistogram(requests + 16);
        Map<String, LatencyHistogram> checkoutLat = new ConcurrentHashMap<>();
        Map<String, AtomicInteger> checkouts = new ConcurrentHashMap<>();
        Map<String, Map<String, AtomicInteger>> bought = new ConcurrentHashMap<>();
        for (String m : MODES) {
            checkoutLat.put(m, new LatencyHistogram(requests + 16));
            checkouts.put(m, new AtomicInteger());
            bought.put(m, new ConcurrentHashMap<>());
        }
        AtomicInteger sent = new AtomicInteger();
        AtomicInteger errors = new AtomicInteger();
        AtomicReference<String> firstError = new AtomicReference<>();
        List<String> problems = new ArrayList<>();
        try {
            int sessions = Math.max(1, requests / 5);
            long start = System.nanoTime();
            List<Future<?>> futures = new ArrayList<>();
            for (int c = 0; c < clients; c++) {
                int client = c;
                int share = sessions / clients + (c < sessions % clients ? 1 : 0);
                futures.add(pool.submit(() -> {
                    for (int i = 0; i < share; i++) {
                        String mode = MODES.get((client + i) % MODES.size());
                        // a few hot products, as on Black Friday: concurrent checkouts contend for their stock rows
                        String sku = Seed.sku(1 + (client * 7 + i * 3) % 5);
                        String other = Seed.sku(1 + (client * 13 + i * 11) % PRODUCTS);
                        String user = "lt-" + client + "-" + i;
                        String q = "?mode=" + mode;
                        step(http, all, null, sent, errors, firstError, "GET", base + "/products/" + other + q, null,
                                200, null);
                        step(http, all, null, sent, errors, firstError, "GET", base + "/products/" + sku + q, null,
                                200, null);
                        step(http, all, null, sent, errors, firstError, "POST", base + "/cart/" + user + "/items" + q,
                                "{\"sku\":\"" + sku + "\",\"qty\":1}", 200, null);
                        step(http, all, null, sent, errors, firstError, "GET", base + "/cart/" + user + q, null, 200,
                                null);
                        checkouts.get(mode).incrementAndGet();
                        boolean ok = step(http, all, checkoutLat.get(mode), sent, errors, firstError, "POST",
                                base + "/checkout" + q, "{\"userId\":\"" + user + "\",\"checkoutId\":\"" + user + "\"}",
                                201, "\"outcome\":\"CONFIRMED\"");
                        if (ok) {
                            bought.get(mode).computeIfAbsent(sku, k -> new AtomicInteger()).incrementAndGet();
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
            for (String mode : MODES) {
                for (int i = 1; i <= 5; i++) {
                    String sku = Seed.sku(i);
                    int sold = bought.get(mode).getOrDefault(sku, new AtomicInteger()).get();
                    HttpResponse<String> r = call(http, "GET", base + "/stock/" + sku + "?mode=" + mode, null);
                    long available = ((Number) Json.parseObject(r.body()).get("available")).longValue();
                    if (available != STOCK - sold) {
                        problems.add(mode + ": " + sku + " has " + available + " available, expected "
                                + (STOCK - sold));
                    }
                }
            }
            String scrape = call(http, "GET", base + "/metrics", null).body();
            for (String mode : MODES) {
                int n = checkouts.get(mode).get();
                String line = "http_requests_total{service=\"shop\",mode=\"" + mode
                        + "\",route=\"/checkout\",status=\"201\"} " + n;
                if (n > 0 && !scrape.contains(line + "\n")) {
                    problems.add("/metrics does not report " + line);
                }
            }
            int total = sent.get();
            Map<String, Integer> perMode = new LinkedHashMap<>();
            Map<String, Double> p50 = new LinkedHashMap<>();
            Map<String, Double> p99 = new LinkedHashMap<>();
            for (String mode : MODES) {
                perMode.put(mode, checkouts.get(mode).get());
                p50.put(mode, checkoutLat.get(mode).percentileMicros(0.50) / 1000.0);
                p99.put(mode, checkoutLat.get(mode).percentileMicros(0.99) / 1000.0);
            }
            return new Result(total, perMode, errors.get(), seconds, total / seconds,
                    all.percentileMicros(0.50) / 1000.0, all.percentileMicros(0.95) / 1000.0,
                    all.percentileMicros(0.99) / 1000.0, p50, p99, problems);
        } finally {
            pool.shutdownNow();
            server.stop();
            micro.close();
        }
    }

    /**
     * Prints a result.
     *
     * @param r the result
     */
    public static void print(Result r) {
        System.out.println("(b) Real HTTP run (in-process servers on free ports; machine-dependent, only printed):");
        System.out.printf(Locale.ROOT, "    %d requests (%d checkouts per mode) in %.2f s = %.0f req/s%n",
                r.requests(), r.checkouts().get("monolith"), r.seconds(), r.requestsPerSec());
        System.out.printf(Locale.ROOT, "    latency over all requests: p50 %.2f ms, p95 %.2f ms, p99 %.2f ms%n",
                r.p50Ms(), r.p95Ms(), r.p99Ms());
        for (String mode : MODES) {
            System.out.printf(Locale.ROOT, "    checkout %-13s p50 %6.2f ms, p99 %6.2f ms%n", mode,
                    r.checkoutP50Ms().get(mode), r.checkoutP99Ms().get(mode));
        }
        System.out.printf(Locale.ROOT, "    errors %d; checks (every checkout CONFIRMED, stock sold = units bought, "
                + "/metrics agrees): %s%n", r.errors(), r.problems().isEmpty() ? "OK" : "FAILED");
    }

    private static boolean step(HttpClient http, LatencyHistogram all, LatencyHistogram own, AtomicInteger sent,
                                AtomicInteger errors, AtomicReference<String> first, String method, String url,
                                String body, int status, String mustContain) {
        long t0 = System.nanoTime();
        sent.incrementAndGet();
        try {
            HttpResponse<String> r = call(http, method, url, body);
            long us = (System.nanoTime() - t0) / 1000;
            all.record(us);
            if (own != null) {
                own.record(us);
            }
            if (r.statusCode() != status || (mustContain != null && !r.body().contains(mustContain))) {
                errors.incrementAndGet();
                first.compareAndSet(null, method + " " + url + " -> HTTP " + r.statusCode() + " " + r.body());
                return false;
            }
            return true;
        } catch (Exception e) {
            all.record((System.nanoTime() - t0) / 1000);
            errors.incrementAndGet();
            first.compareAndSet(null, method + " " + url + " -> " + e);
            return false;
        }
    }

    private static HttpResponse<String> call(HttpClient http, String method, String url, String body)
            throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(10));
        b.header("Content-Type", "application/json");
        b.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }
}
