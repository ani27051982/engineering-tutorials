package com.tutorials.degradation.loadtest;

import com.tutorials.degradation.GracefulDegradationApplication;
import com.tutorials.degradation.http.Json;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;

/**
 * A short load run against the real HTTP server on a free port, with faults injected through
 * the API halfway through. It checks correctness, not speed: every response is 200 or 503,
 * headers agree with the body, request ids come back and reach the log, and the counters on
 * {@code GET /metrics} match what the clients sent. Timings depend on the machine.
 *
 * @author Animesh Kumar Dubey
 */
public final class HttpLoadRun {

    /**
     * Result of one run.
     *
     * @param requests  product page requests sent
     * @param full      pages fully rendered
     * @param degraded  pages served with fallbacks
     * @param failed    503 pages
     * @param checkouts checkouts sent
     * @param seconds   wall time
     * @param p50Ms     client-side median
     * @param p95Ms     client-side p95
     * @param p99Ms     client-side p99
     * @param problems  correctness problems found (empty when all is well)
     */
    public record Result(int requests, long full, long degraded, long failed, int checkouts, double seconds,
                         double p50Ms, double p95Ms, double p99Ms, List<String> problems) {

        /** @return requests per second */
        public double rps() {
            return seconds == 0 ? 0 : requests / seconds;
        }

        /** @return a one-line summary */
        public String summary() {
            return String.format(java.util.Locale.ROOT,
                    "%d pages in %.2f s (%.0f/s): full %d, degraded %d, failed %d; %d checkouts; "
                            + "client p50 %.1f ms, p95 %.1f ms, p99 %.1f ms; problems %d",
                    requests, seconds, rps(), full, degraded, failed, checkouts, p50Ms, p95Ms, p99Ms,
                    problems.size());
        }
    }

    private HttpLoadRun() {
    }

    /**
     * Runs the load.
     *
     * @param requests total product page requests
     * @param clients  concurrent clients
     * @return the result
     * @throws Exception if the server cannot start
     */
    public static Result run(int requests, int clients) throws Exception {
        List<String> problems = Collections.synchronizedList(new ArrayList<>());
        Map<String, Boolean> logged = new ConcurrentHashMap<>();
        var app = GracefulDegradationApplication.start(0, GracefulDegradationApplication.demoConfig(), line -> {
            if (line.contains("\"msg\":\"request\"")) {
                Object id = Json.parseObject(line).get("requestId");
                if (id != null) {
                    logged.put(id.toString(), Boolean.TRUE);
                }
            }
        });
        String base = "http://127.0.0.1:" + app.server().port();
        HttpClient http = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(5)).build();
        String[] regions = {"eu", "us", "ap"};
        LongAdder full = new LongAdder();
        LongAdder degraded = new LongAdder();
        LongAdder failed = new LongAdder();
        long[] latencies = new long[requests];
        AtomicInteger next = new AtomicInteger();
        AtomicInteger checkouts = new AtomicInteger();
        long t0 = System.nanoTime();
        try {
            try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
                for (int c = 0; c < clients; c++) {
                    pool.submit(() -> {
                        int i;
                        while ((i = next.getAndIncrement()) < requests) {
                            if (i == requests / 3) {
                                injectFaults(http, base, problems);
                            }
                            if (i == 2 * requests / 3) {
                                send(http, HttpRequest.newBuilder(URI.create(base + "/faults")).DELETE(), problems);
                            }
                            String region = regions[i % regions.length];
                            // a skewed SKU mix: a few hot products, a long tail
                            int sku = 1 + (int) ((i * 2_654_435_761L & 0xffff) % ((i % 4 == 0) ? 500 : 8));
                            String id = "load-" + i;
                            long s = System.nanoTime();
                            HttpResponse<String> r = get(http, base + "/products/sku-" + sku + "?region=" + region
                                    + "&user=u" + (i % 97), id, problems);
                            latencies[i] = System.nanoTime() - s;
                            if (r == null) {
                                continue;
                            }
                            check(r, id, full, degraded, failed, problems);
                            if (i % 50 == 0 && r.statusCode() == 200 && checkout(http, base, r, region, problems)) {
                                checkouts.incrementAndGet();
                            }
                        }
                        return null;
                    });
                }
            }
            double seconds = (System.nanoTime() - t0) / 1e9;
            // the server counts a request just after it sends the response, so give the last
            // few responses a moment to be counted before calling a mismatch a problem
            List<String> metricProblems = List.of();
            for (int attempt = 0; attempt < 40; attempt++) {
                metricProblems = new ArrayList<>();
                checkMetrics(http, base, requests, checkouts.get(), metricProblems);
                if (metricProblems.isEmpty()) {
                    break;
                }
                Thread.sleep(50);
            }
            problems.addAll(metricProblems);
            for (int attempt = 0; attempt < 40 && logged.size() < requests; attempt++) {
                Thread.sleep(50);
            }
            for (int i = 0; i < requests; i++) {
                if (!logged.containsKey("load-" + i)) {
                    problems.add("no log line for load-" + i);
                    break;
                }
            }
            long[] sorted = latencies.clone();
            Arrays.sort(sorted);
            return new Result(requests, full.sum(), degraded.sum(), failed.sum(), checkouts.get(), seconds,
                    pct(sorted, 0.50), pct(sorted, 0.95), pct(sorted, 0.99), List.copyOf(problems));
        } finally {
            app.stop();
        }
    }

    private static double pct(long[] sorted, double q) {
        long v = sorted[Math.max(0, (int) Math.ceil(q * sorted.length) - 1)];
        return Math.round(v / 100_000.0) / 10.0;
    }

    private static void injectFaults(HttpClient http, String base, List<String> problems) {
        String[] faults = {
            "{\"dependency\":\"recommendations\",\"region\":\"eu\",\"mode\":\"hang\",\"seconds\":60}",
            "{\"dependency\":\"price\",\"region\":\"us\",\"mode\":\"errors\",\"errorRate\":0.4,\"seconds\":60}",
            "{\"dependency\":\"reviews\",\"mode\":\"slow\",\"addMs\":30,\"seconds\":60}",
            "{\"dependency\":\"catalogue\",\"region\":\"ap\",\"shard\":2,\"mode\":\"slow\",\"addMs\":40,"
                    + "\"seconds\":60}"};
        for (String f : faults) {
            HttpResponse<String> r = send(http, HttpRequest.newBuilder(URI.create(base + "/faults"))
                    .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(f)),
                    problems);
            if (r != null && r.statusCode() != 201) {
                problems.add("POST /faults returned " + r.statusCode());
            }
        }
    }

    private static HttpResponse<String> get(HttpClient http, String url, String id, List<String> problems) {
        return send(http, HttpRequest.newBuilder(URI.create(url)).header("X-Request-Id", id).GET(), problems);
    }

    private static HttpResponse<String> send(HttpClient http, HttpRequest.Builder b, List<String> problems) {
        try {
            return http.send(b.timeout(Duration.ofSeconds(10)).build(), HttpResponse.BodyHandlers.ofString());
        } catch (Exception e) {
            problems.add("request failed: " + e);
            return null;
        }
    }

    private static void check(HttpResponse<String> r, String id, LongAdder full, LongAdder degraded,
                              LongAdder failed, List<String> problems) {
        String echoed = r.headers().firstValue("X-Request-Id").orElse("");
        if (!echoed.equals(id)) {
            problems.add(id + ": X-Request-Id came back as '" + echoed + "'");
        }
        Map<String, Object> body;
        try {
            body = Json.parseObject(r.body());
        } catch (RuntimeException e) {
            problems.add(id + ": body is not JSON");
            return;
        }
        String status = String.valueOf(body.get("status"));
        String level = r.headers().firstValue("X-Degradation-Level").orElse("?");
        if (!level.equals(String.valueOf(body.get("brownoutLevel")))) {
            problems.add(id + ": X-Degradation-Level " + level + " but body level " + body.get("brownoutLevel"));
        }
        boolean hasDegradedHeader = r.headers().firstValue("X-Degraded").isPresent();
        switch (status) {
            case "FULL" -> {
                full.increment();
                if (r.statusCode() != 200 || hasDegradedHeader) {
                    problems.add(id + ": FULL page with status " + r.statusCode() + " or an X-Degraded header");
                }
            }
            case "DEGRADED" -> {
                degraded.increment();
                if (r.statusCode() != 200 || !hasDegradedHeader) {
                    problems.add(id + ": DEGRADED page with status " + r.statusCode() + " and no X-Degraded");
                }
            }
            case "FAILED" -> {
                failed.increment();
                if (r.statusCode() != 503 || r.headers().firstValue("Retry-After").isEmpty()) {
                    problems.add(id + ": FAILED page without 503 and Retry-After");
                }
            }
            default -> problems.add(id + ": unexpected status " + r.statusCode() + " " + status);
        }
    }

    @SuppressWarnings("unchecked")
    private static boolean checkout(HttpClient http, String base, HttpResponse<String> page, String region,
                                 List<String> problems) {
        Map<String, Object> body = Json.parseObject(page.body());
        Map<String, Object> comps = (Map<String, Object>) body.get("components");
        Map<String, Object> price = comps == null ? null : (Map<String, Object>) comps.get("price");
        if (price == null || !(price.get("value") instanceof Map<?, ?> v)) {
            return false; // no price shown, so no buy box
        }
        Object amount = ((Map<String, Object>) v).get("amountMinor");
        String json = "{\"region\":\"" + region + "\",\"sku\":\"" + body.get("sku") + "\",\"qty\":1,"
                + "\"shownPriceMinor\":" + amount + "}";
        HttpResponse<String> r = send(http, HttpRequest.newBuilder(URI.create(base + "/checkout"))
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(json)), problems);
        if (r != null && r.statusCode() != 200 && r.statusCode() != 409 && r.statusCode() != 503) {
            problems.add("checkout returned " + r.statusCode() + ": " + r.body());
        }
        return r != null;
    }

    private static void checkMetrics(HttpClient http, String base, int requests, int checkouts,
                                     List<String> problems) {
        HttpResponse<String> r = send(http, HttpRequest.newBuilder(URI.create(base + "/metrics")).GET(), problems);
        if (r == null || r.statusCode() != 200) {
            problems.add("GET /metrics failed");
            return;
        }
        double pages = sum(r.body(), "page_requests_total");
        double checkout = sum(r.body(), "checkout_total");
        if (pages != requests) {
            problems.add("page_requests_total " + pages + " but " + requests + " pages were requested");
        }
        if (checkout != checkouts) {
            problems.add("checkout_total " + checkout + " but " + checkouts + " checkouts were sent");
        }
        double http200 = 0;
        for (String line : r.body().split("\n")) {
            if (line.startsWith("http_requests_total{") && line.contains("route=\"GET /products/{sku}\"")) {
                http200 += Double.parseDouble(line.substring(line.lastIndexOf(' ') + 1));
            }
        }
        if (http200 != requests) {
            problems.add("http_requests_total for product pages is " + http200 + ", expected " + requests);
        }
    }

    static double sum(String text, String name) {
        double total = 0;
        for (String line : text.split("\n")) {
            if (line.startsWith(name + "{") || line.startsWith(name + " ")) {
                total += Double.parseDouble(line.substring(line.lastIndexOf(' ') + 1));
            }
        }
        return total;
    }

    /**
     * Runs once and prints the result.
     *
     * @param args optional request count and client count
     * @throws Exception on failure
     */
    public static void main(String[] args) throws Exception {
        int n = args.length > 0 ? Integer.parseInt(args[0]) : 3_000;
        int c = args.length > 1 ? Integer.parseInt(args[1]) : 16;
        Result r = run(n, c);
        System.out.println(r.summary());
        r.problems().stream().limit(20).forEach(p -> System.out.println("  problem: " + p));
        if (!r.problems().isEmpty()) {
            System.exit(1);
        }
    }
}
