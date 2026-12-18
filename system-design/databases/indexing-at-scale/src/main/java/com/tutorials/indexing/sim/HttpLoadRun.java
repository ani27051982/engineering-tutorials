package com.tutorials.indexing.sim;

import com.tutorials.indexing.IndexingService;
import com.tutorials.indexing.http.IndexingHttpServer;
import com.tutorials.indexing.http.Json;
import com.tutorials.indexing.metrics.LatencyHistogram;
import com.tutorials.indexing.metrics.Metrics;
import com.tutorials.indexing.support.TimeSource;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * A short load run against the real HTTP service on a free port, with an online index build
 * running at the same time. Each client thread owns one user in the table and one in the sharded
 * cluster and repeats eight requests: insert an order, read it back by id, query its user's orders
 * through the index (the plan must be an index-only scan and every order the client inserted must
 * be there), explain a range query, insert into the sharded table, and read the user's sharded
 * orders through the local index, the synchronous global index (both must show every insert) and
 * the asynchronous global index (it may lag, never show more). Speed depends on the machine and
 * is only printed; correctness is checked, and so is {@code /metrics}.
 *
 * @author Animesh Kumar Dubey
 */
public final class HttpLoadRun {

    /**
     * Outcome of a run.
     *
     * @param requests       requests sent
     * @param seconds        wall-clock duration of the requests
     * @param requestsPerSec requests per second
     * @param p50Ms          median latency seen by the clients
     * @param p95Ms          95th percentile
     * @param p99Ms          99th percentile
     * @param errors         failed requests or failed checks
     * @param asyncStaleShare share of async global index reads that missed a write of the client
     * @param indexBuiltOnline whether the online build finished during the run and verified
     * @param problems       failed correctness checks (empty when all is well)
     */
    public record Result(int requests, double seconds, double requestsPerSec, double p50Ms, double p95Ms,
                         double p99Ms, int errors, double asyncStaleShare, boolean indexBuiltOnline,
                         List<String> problems) {
    }

    private static final int STEPS = 8;
    private static final long TABLE_USER_BASE = 100_000;
    private static final long SHARD_USER_BASE = 1_000_000;

    private HttpLoadRun() {
    }

    /**
     * Runs the load.
     *
     * @param clients  concurrent client threads
     * @param requests total requests (rounded down to whole rounds of eight)
     * @return the outcome
     * @throws Exception if the server cannot start
     */
    public static Result run(int clients, int requests) throws Exception {
        return run(clients, requests, IndexingService.Config.defaults());
    }

    /**
     * Runs the load against a service with the given settings (background work must be on).
     *
     * @param clients  concurrent client threads
     * @param requests total requests (rounded down to whole rounds of eight)
     * @param config   service settings
     * @return the outcome
     * @throws Exception if the server cannot start
     */
    public static Result run(int clients, int requests, IndexingService.Config config) throws Exception {
        Metrics metrics = new Metrics();
        IndexingService service = new IndexingService(config, TimeSource.system(), metrics, line -> { });
        IndexingHttpServer server = new IndexingHttpServer(0, service, metrics, line -> { });
        service.start();
        server.start();
        String base = "http://127.0.0.1:" + server.port();
        HttpClient http = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY)
                .connectTimeout(Duration.ofSeconds(5)).build();
        ExecutorService pool = Executors.newFixedThreadPool(clients);
        LatencyHistogram latency = new LatencyHistogram(requests + 16);
        AtomicInteger sent = new AtomicInteger();
        AtomicInteger inserts = new AtomicInteger();
        AtomicInteger errors = new AtomicInteger();
        AtomicInteger asyncReads = new AtomicInteger();
        AtomicInteger asyncStale = new AtomicInteger();
        AtomicReference<String> firstError = new AtomicReference<>();
        List<String> problems = new ArrayList<>();
        try {
            long start = System.nanoTime();
            HttpResponse<String> build = call(http, "POST", base + "/indexes",
                    "{\"name\":\"orders_country_created\",\"columns\":[\"country\",\"createdAt\"],\"mode\":\"online\"}");
            if (build.statusCode() != 202) {
                problems.add("online index build -> HTTP " + build.statusCode() + " " + build.body());
            }
            List<Future<?>> futures = new ArrayList<>();
            int rounds = Math.max(1, requests / STEPS / clients);
            for (int c = 0; c < clients; c++) {
                long user = TABLE_USER_BASE + c;
                long shardUser = SHARD_USER_BASE + c;
                futures.add(pool.submit(() -> {
                    Set<Long> mine = new HashSet<>();
                    int shardInserts = 0;
                    for (int i = 0; i < rounds; i++) {
                        long id = -1;
                        for (int step = 0; step < STEPS; step++) {
                            long t0 = System.nanoTime();
                            try {
                                String what;
                                HttpResponse<String> r;
                                Map<String, Object> body;
                                switch (step) {
                                    case 0 -> {
                                        r = call(http, "POST", base + "/orders",
                                                "{\"userId\":" + user + ",\"status\":\"pending\"}");
                                        what = expect(r, 201);
                                        if (what == null) {
                                            id = ((Number) Json.parseObject(r.body()).get("id")).longValue();
                                            mine.add(id);
                                            inserts.incrementAndGet();
                                        }
                                    }
                                    case 1 -> {
                                        r = call(http, "GET", base + "/orders/" + id, null);
                                        what = expect(r, 200);
                                        if (what == null && ((Number) Json.parseObject(r.body()).get("userId"))
                                                .longValue() != user) {
                                            what = "order " + id + " has another user";
                                        }
                                    }
                                    case 2 -> {
                                        r = call(http, "GET", base + "/query?userId=" + user
                                                + "&select=id,amount&limit=1000", null);
                                        what = expect(r, 200);
                                        if (what == null) {
                                            body = Json.parseObject(r.body());
                                            Map<?, ?> plan = (Map<?, ?>) body.get("plan");
                                            Set<Long> got = new HashSet<>();
                                            for (Object o : (List<?>) body.get("rows")) {
                                                got.add(((Number) ((Map<?, ?>) o).get("id")).longValue());
                                            }
                                            if (!"IndexOnlyScan".equals(plan.get("plan"))) {
                                                what = "query by user chose " + plan.get("plan");
                                            } else if (!got.equals(mine)) {
                                                what = "index returned " + got.size() + " orders, client inserted "
                                                        + mine.size();
                                            }
                                        }
                                    }
                                    case 3 -> {
                                        r = call(http, "GET", base + "/explain?status=pending&createdAt="
                                                + "1767300000..1767400000", null);
                                        what = expect(r, 200);
                                    }
                                    case 4 -> {
                                        r = call(http, "POST", base + "/sharded/orders",
                                                "{\"userId\":" + shardUser + ",\"amount\":" + (1000 + i) + "}");
                                        what = expect(r, 201);
                                        if (what == null) {
                                            shardInserts++;
                                        }
                                    }
                                    default -> {
                                        String index = step == 5 ? "local" : step == 6 ? "global-sync" : "global";
                                        r = call(http, "GET", base + "/sharded/orders?userId=" + shardUser + "&index="
                                                + index + (step == 7 ? "&covering=true" : ""), null);
                                        what = expect(r, 200);
                                        if (what == null) {
                                            int count = ((Number) Json.parseObject(r.body()).get("count")).intValue();
                                            if (step == 7) {
                                                asyncReads.incrementAndGet();
                                                if (count < shardInserts) {
                                                    asyncStale.incrementAndGet();
                                                } else if (count > shardInserts) {
                                                    what = "async global index shows " + count + " orders, "
                                                            + shardInserts + " were written";
                                                }
                                            } else if (count != shardInserts) {
                                                what = index + " index shows " + count + " orders, " + shardInserts
                                                        + " were written";
                                            }
                                        }
                                    }
                                }
                                latency.record((System.nanoTime() - t0) / 1000);
                                sent.incrementAndGet();
                                if (what != null) {
                                    fail(errors, firstError, what);
                                }
                            } catch (Exception e) {
                                latency.record((System.nanoTime() - t0) / 1000);
                                sent.incrementAndGet();
                                fail(errors, firstError, e.toString());
                            }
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
            boolean ready = false;
            for (int i = 0; i < 500 && !ready; i++) {
                Map<String, Object> idx = Json.parseObject(
                        call(http, "GET", base + "/indexes/orders_country_created", null).body());
                ready = "ready".equals(idx.get("state"));
                if (!ready) {
                    Thread.sleep(10);
                }
            }
            String check = service.verify("orders_country_created");
            if (!ready) {
                problems.add("the online index build did not finish");
            } else if (check != null) {
                problems.add("online-built index is wrong: " + check);
            }
            for (String idx : List.of("orders_pkey", "orders_user_created", "orders_pending")) {
                String v = service.verify(idx);
                if (v != null) {
                    problems.add(v);
                }
            }
            String scrape = call(http, "GET", base + "/metrics", null).body();
            String line = "indexing_http_requests_total{route=\"orders_insert\",code=\"2xx\"} " + inserts.get();
            if (!scrape.contains(line + "\n")) {
                problems.add("/metrics does not report " + line);
            }
            if (!scrape.contains("indexing_index_build_progress{index=\"orders_country_created\"} 1")) {
                problems.add("/metrics does not show the online build finished");
            }
            return new Result(sent.get(), seconds, sent.get() / seconds, latency.percentileMicros(0.50) / 1000.0,
                    latency.percentileMicros(0.95) / 1000.0, latency.percentileMicros(0.99) / 1000.0, errors.get(),
                    asyncReads.get() == 0 ? 0 : asyncStale.get() / (double) asyncReads.get(),
                    ready && check == null, problems);
        } finally {
            pool.shutdownNow();
            server.stop();
            service.stop();
        }
    }

    private static String expect(HttpResponse<String> r, int status) {
        return r.statusCode() == status ? null
                : r.request().method() + " " + r.uri().getPath() + " -> HTTP " + r.statusCode() + " " + r.body();
    }

    /**
     * Prints a result.
     *
     * @param r the result
     */
    public static void print(Result r) {
        System.out.println("(b) Real HTTP run (in-process server on a free port; machine-dependent, only printed):");
        System.out.printf(Locale.ROOT, "    %d requests (inserts, reads, planned queries, sharded writes and reads) in "
                + "%.2f s = %.0f req/s%n", r.requests(), r.seconds(), r.requestsPerSec());
        System.out.printf(Locale.ROOT, "    latency p50 %.2f ms, p95 %.2f ms, p99 %.2f ms; %.0f%% of async global index "
                + "reads missed the client's last write%n", r.p50Ms(), r.p95Ms(), r.p99Ms(), r.asyncStaleShare() * 100);
        System.out.printf(Locale.ROOT, "    errors %d; online index build during the run: %s; checks (read-your-writes "
                + "through the index, local and sync global, indexes verify, /metrics agrees): %s%n", r.errors(),
                r.indexBuiltOnline() ? "ready and verified" : "NOT verified", r.problems().isEmpty() ? "OK" : "FAILED");
    }

    private static void fail(AtomicInteger errors, AtomicReference<String> first, String what) {
        errors.incrementAndGet();
        first.compareAndSet(null, what);
    }

    private static HttpResponse<String> call(HttpClient http, String method, String url, String body)
            throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(10));
        b.header("Content-Type", "application/json");
        b.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }
}
