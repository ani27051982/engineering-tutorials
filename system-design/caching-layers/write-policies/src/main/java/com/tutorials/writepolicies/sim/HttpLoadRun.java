package com.tutorials.writepolicies.sim;

import com.tutorials.writepolicies.WritePoliciesService;
import com.tutorials.writepolicies.http.ItemsHttpServer;
import com.tutorials.writepolicies.http.Json;
import com.tutorials.writepolicies.metrics.LatencyHistogram;
import com.tutorials.writepolicies.metrics.Metrics;
import com.tutorials.writepolicies.support.TimeSource;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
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
 * A short load run against the real HTTP service on a free port, flushes and refreshes
 * running in the background. Each of N client threads owns its own keys and cycles through
 * every policy: one {@code PUT} then three {@code GET}s of the same key (25% writes). Speed
 * depends on the machine and is only printed; correctness is checked: no errors, every
 * read sees at least the version its own client wrote (read-your-writes, no stale reads),
 * after a flush the database holds the last acknowledged version of every key (no lost
 * writes), and {@code /metrics} agrees with the clients.
 *
 * @author Animesh Kumar Dubey
 */
public final class HttpLoadRun {

    /**
     * Outcome of a run.
     *
     * @param requests       requests sent
     * @param writes         PUT /items/{id}
     * @param reads          GET /items/{id}
     * @param errors         unexpected status codes, stale reads or exceptions
     * @param seconds        wall-clock duration of the requests
     * @param requestsPerSec requests per second
     * @param p50Ms          median latency seen by the clients
     * @param p95Ms          95th percentile
     * @param p99Ms          99th percentile
     * @param cacheReadShare share of reads served by the cache
     * @param problems       failed correctness checks (empty when all is well)
     */
    public record Result(int requests, int writes, int reads, int errors, double seconds, double requestsPerSec,
                         double p50Ms, double p95Ms, double p99Ms, double cacheReadShare, List<String> problems) {
    }

    private static final int KEYS_PER_CLIENT = 25;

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
        WritePoliciesService service = new WritePoliciesService(WritePoliciesService.Config.defaults(),
                TimeSource.system(), metrics, line -> { });
        ItemsHttpServer server = new ItemsHttpServer(0, service, metrics, line -> { });
        service.start(5);
        server.start();
        String base = "http://127.0.0.1:" + server.port();
        List<String> policies = service.policies();
        HttpClient http = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY)
                .connectTimeout(Duration.ofSeconds(5)).build();
        ExecutorService pool = Executors.newFixedThreadPool(clients);
        LatencyHistogram latency = new LatencyHistogram(requests + 16);
        AtomicInteger writes = new AtomicInteger();
        AtomicInteger reads = new AtomicInteger();
        AtomicInteger cacheReads = new AtomicInteger();
        AtomicInteger errors = new AtomicInteger();
        AtomicReference<String> firstError = new AtomicReference<>();
        Map<String, Long> lastVersion = new ConcurrentHashMap<>();
        Map<String, AtomicInteger> writesPerPolicy = new ConcurrentHashMap<>();
        List<String> problems = new ArrayList<>();
        try {
            long start = System.nanoTime();
            List<Future<?>> futures = new ArrayList<>();
            for (int c = 0; c < clients; c++) {
                int client = c;
                int share = requests / clients + (c < requests % clients ? 1 : 0);
                futures.add(pool.submit(() -> {
                    for (int i = 0; i < share; i++) {
                        int block = i / 4;
                        String policy = policies.get(block % policies.size());
                        String key = "c" + client + "-k" + (block / policies.size()) % KEYS_PER_CLIENT;
                        String url = base + "/items/" + key + "?policy=" + policy;
                        String slot = policy + "/" + key;
                        long t0 = System.nanoTime();
                        try {
                            if (i % 4 == 0) {
                                HttpResponse<String> r = call(http, "PUT", url, "{\"value\":\"v" + i + "\"}");
                                latency.record((System.nanoTime() - t0) / 1000);
                                writes.incrementAndGet();
                                writesPerPolicy.computeIfAbsent(policy, k -> new AtomicInteger()).incrementAndGet();
                                if (r.statusCode() != 200) {
                                    fail(errors, firstError, "PUT " + slot + " -> HTTP " + r.statusCode());
                                    continue;
                                }
                                lastVersion.put(slot, ((Number) Json.parseObject(r.body()).get("version")).longValue());
                            } else {
                                HttpResponse<String> r = call(http, "GET", url, null);
                                latency.record((System.nanoTime() - t0) / 1000);
                                reads.incrementAndGet();
                                if (r.statusCode() != 200) {
                                    fail(errors, firstError, "GET " + slot + " -> HTTP " + r.statusCode());
                                    continue;
                                }
                                Map<String, Object> body = Json.parseObject(r.body());
                                long version = ((Number) body.get("version")).longValue();
                                if (String.valueOf(body.get("source")).startsWith("cache")) {
                                    cacheReads.incrementAndGet();
                                }
                                long wrote = lastVersion.getOrDefault(slot, 0L);
                                if (version < wrote) {
                                    fail(errors, firstError, "GET " + slot + " returned version " + version
                                            + " after this client wrote " + wrote);
                                }
                            }
                        } catch (Exception e) {
                            latency.record((System.nanoTime() - t0) / 1000);
                            fail(errors, firstError, e.toString());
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
            for (String policy : policies) {
                call(http, "POST", base + "/admin/flush?policy=" + policy, "{}");
            }
            for (Map.Entry<String, Long> e : lastVersion.entrySet()) {
                String[] parts = e.getKey().split("/", 2);
                long inDb = service.databaseVersion(parts[0], parts[1]);
                if (inDb != e.getValue()) {
                    problems.add("database holds version " + inDb + " of " + e.getKey() + ", last acknowledged "
                            + e.getValue());
                    break;
                }
            }
            String scrape = call(http, "GET", base + "/metrics", null).body();
            for (String policy : policies) {
                int n = writesPerPolicy.getOrDefault(policy, new AtomicInteger()).get();
                String line = "cache_requests_total{policy=\"" + policy + "\",op=\"write\",result=\"ok\"} " + n;
                if (n > 0 && !scrape.contains(line + "\n")) {
                    problems.add("/metrics does not report " + line);
                }
                String stale = "cache_stale_reads_total{policy=\"" + policy + "\"} 0";
                if (!scrape.contains(stale + "\n")) {
                    problems.add("/metrics does not report " + stale);
                }
            }
            int total = writes.get() + reads.get();
            return new Result(total, writes.get(), reads.get(), errors.get(), seconds, total / seconds,
                    latency.percentileMicros(0.50) / 1000.0, latency.percentileMicros(0.95) / 1000.0,
                    latency.percentileMicros(0.99) / 1000.0,
                    reads.get() == 0 ? 0 : cacheReads.get() / (double) reads.get(), problems);
        } finally {
            pool.shutdownNow();
            server.stop();
            service.stop();
        }
    }

    /**
     * Prints a result.
     *
     * @param r the result
     */
    public static void print(Result r) {
        System.out.println("(b) Real HTTP run (in-process server on a free port; machine-dependent, only printed):");
        System.out.printf(Locale.ROOT, "    %d requests (%d PUT, %d GET) over every policy in %.2f s = %.0f req/s%n",
                r.requests(), r.writes(), r.reads(), r.seconds(), r.requestsPerSec());
        System.out.printf(Locale.ROOT, "    latency p50 %.2f ms, p95 %.2f ms, p99 %.2f ms; %.0f%% of reads from the "
                + "cache%n", r.p50Ms(), r.p95Ms(), r.p99Ms(), r.cacheReadShare() * 100);
        System.out.printf(Locale.ROOT, "    errors %d; checks (read-your-writes, no lost writes after flush, /metrics "
                + "agrees): %s%n", r.errors(), r.problems().isEmpty() ? "OK" : "FAILED");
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
