package com.tutorials.messagequeue.loadtest;

import com.tutorials.messagequeue.Broker;
import com.tutorials.messagequeue.http.Json;
import com.tutorials.messagequeue.http.MessageQueueHttpServer;
import com.tutorials.messagequeue.metrics.LatencyHistogram;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A short load run against the real HTTP server on a free port: N client threads send
 * produce requests (80%) and direct fetches (20%). Speed depends on the machine and is
 * only printed; correctness is checked: no errors, every produced record is in the log
 * (each value is read back),
 * and the server's own {@code /metrics} counters agree with the client's counts.
 *
 * @author Animesh Kumar Dubey
 */
public final class HttpLoadRun {

    /**
     * Outcome of a run.
     *
     * @param requests       requests sent
     * @param produced       produce requests
     * @param fetched        fetch requests
     * @param errors         non-2xx answers or exceptions
     * @param seconds        wall-clock duration
     * @param requestsPerSec requests per second
     * @param p50Ms          median latency seen by the clients
     * @param p95Ms          95th percentile
     * @param p99Ms          99th percentile
     * @param problems       failed correctness checks (empty when all is well)
     */
    public record Result(int requests, int produced, int fetched, int errors, double seconds, double requestsPerSec,
                         double p50Ms, double p95Ms, double p99Ms, List<String> problems) {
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
        MessageQueueHttpServer server = new MessageQueueHttpServer(0, new Broker(Clock.systemUTC()));
        server.start();
        String base = "http://127.0.0.1:" + server.port();
        HttpClient http = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY)
                .connectTimeout(Duration.ofSeconds(5)).build();
        ExecutorService pool = Executors.newFixedThreadPool(clients);
        LatencyHistogram latency = new LatencyHistogram(requests + 16);
        AtomicInteger produced = new AtomicInteger();
        AtomicInteger fetched = new AtomicInteger();
        AtomicInteger errors = new AtomicInteger();
        java.util.concurrent.atomic.AtomicReference<String> firstError = new java.util.concurrent.atomic.AtomicReference<>();
        Set<String> acknowledged = ConcurrentHashMap.newKeySet();
        List<String> problems = new ArrayList<>();
        try {
            call(http, "POST", base + "/topics", "{\"name\":\"load\",\"partitions\":6}");
            long start = System.nanoTime();
            List<Future<?>> futures = new ArrayList<>();
            for (int c = 0; c < clients; c++) {
                int client = c;
                int share = requests / clients + (c < requests % clients ? 1 : 0);
                futures.add(pool.submit(() -> {
                    for (int i = 0; i < share; i++) {
                        boolean fetch = i % 5 == 4;
                        String value = "c" + client + "-" + i;
                        long t0 = System.nanoTime();
                        int status;
                        try {
                            status = fetch
                                    ? call(http, "GET", base + "/topics/load/partitions/" + (i % 6)
                                            + "/records?offset=0&max=10", null)
                                    : call(http, "POST", base + "/topics/load/records",
                                            "{\"key\":\"user-" + (client * 1000 + i) % 500 + "\",\"value\":\""
                                                    + value + "\"}");
                        } catch (Exception e) {
                            status = -1;
                            firstError.compareAndSet(null, e.toString());
                        }
                        latency.record((System.nanoTime() - t0) / 1000);
                        (fetch ? fetched : produced).incrementAndGet();
                        if (status < 200 || status >= 300) {
                            firstError.compareAndSet(null, "HTTP " + status);
                            errors.incrementAndGet();
                        } else if (!fetch) {
                            acknowledged.add(value);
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
            long stored = 0;
            Object topic = Json.parse(get(http, base + "/topics/load"));
            Set<String> missing = new HashSet<>(acknowledged);
            for (Object p : (List<?>) ((Map<?, ?>) topic).get("partitions")) {
                long end = (Long) ((Map<?, ?>) p).get("logEndOffset");
                stored += end;
                Object records = Json.parse(get(http, base + "/topics/load/partitions/"
                        + ((Map<?, ?>) p).get("partition") + "/records?offset=0&max=" + (end + 1)));
                for (Object r : (List<?>) records) {
                    missing.remove(((Map<?, ?>) r).get("value"));
                }
            }
            if (stored != produced.get()) {
                problems.add("produced " + produced.get() + " records but the log holds " + stored);
            }
            if (!missing.isEmpty()) {
                problems.add(missing.size() + " acknowledged records are not in the log");
            }
            String scrape = get(http, base + "/metrics");
            String expected = "mq_produce_requests_total{result=\"ok\"} " + produced.get();
            if (!scrape.contains(expected + "\n")) {
                problems.add("/metrics does not report " + expected);
            }
            int total = produced.get() + fetched.get();
            return new Result(total, produced.get(), fetched.get(), errors.get(), seconds, total / seconds,
                    latency.percentileMicros(0.50) / 1000.0, latency.percentileMicros(0.95) / 1000.0,
                    latency.percentileMicros(0.99) / 1000.0, problems);
        } finally {
            pool.shutdownNow();
            server.stop();
        }
    }

    private static int call(HttpClient http, String method, String url, String body) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(10));
        b.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        HttpResponse<String> r = http.send(b.build(), HttpResponse.BodyHandlers.ofString());
        return r.statusCode();
    }

    private static String get(HttpClient http, String url) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(10)).build(),
                HttpResponse.BodyHandlers.ofString()).body();
    }
}
