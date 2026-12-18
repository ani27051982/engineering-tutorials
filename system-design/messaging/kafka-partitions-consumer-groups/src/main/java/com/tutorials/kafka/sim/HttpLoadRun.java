package com.tutorials.kafka.sim;

import com.tutorials.kafka.KafkaApplication;
import com.tutorials.kafka.http.Json;
import com.tutorials.kafka.metrics.LatencyHistogram;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The real half of {@code make load-test}: the HTTP service on a free port, real clients,
 * real threads. Its timings depend on the machine; only its correctness checks are
 * asserted.
 *
 * <p>Half the clients produce batches of 10 keyed records with acks=all (each key belongs
 * to one client and carries a sequence number); the other half join one consumer group and
 * poll and commit until they have seen every acknowledged record. Broker 2 is crashed
 * after a third of the produce requests and restarted after two thirds.
 *
 * <p>Checks: no request fails; every acknowledged record is consumed at least once; in the
 * log every key's sequence numbers are strictly increasing; the group's lag ends at zero;
 * the produced counter in {@code /metrics} matches the acknowledged records.
 *
 * @author Animesh Kumar Dubey
 */
public final class HttpLoadRun {

    /**
     * Outcome.
     *
     * @param produceRequests produce requests sent
     * @param records         records acknowledged
     * @param polls           poll requests
     * @param commits         commit requests
     * @param errors          failed requests
     * @param seconds         wall time
     * @param requestsPerSec  all requests per second
     * @param recordsPerSec   acknowledged records per second
     * @param produceP50Ms    produce request latency, median
     * @param produceP95Ms    95th percentile
     * @param produceP99Ms    99th percentile
     * @param pollP99Ms       poll request latency, 99th percentile
     * @param consumed        records returned by polls (redeliveries included)
     * @param redelivered     records returned more than once (after a rebalance)
     * @param problems        failed checks (empty when all is well)
     */
    public record Result(int produceRequests, int records, int polls, int commits, int errors, double seconds,
                         double requestsPerSec, double recordsPerSec, double produceP50Ms, double produceP95Ms,
                         double produceP99Ms, double pollP99Ms, int consumed, int redelivered, List<String> problems) {
    }

    private HttpLoadRun() {
    }

    /**
     * @param clients         client threads (half produce, half consume)
     * @param produceRequests produce requests in total (10 records each)
     * @return the outcome
     * @throws Exception if the service cannot start
     */
    public static Result run(int clients, int produceRequests) throws Exception {
        KafkaApplication.Running app = KafkaApplication.start(0, 30_000_000, line -> { });
        String base = "http://127.0.0.1:" + app.server().port();
        HttpClient http = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY)
                .connectTimeout(Duration.ofSeconds(5)).build();
        int producers = Math.max(1, clients / 2);
        int consumers = Math.max(1, clients - producers);
        ExecutorService pool = Executors.newFixedThreadPool(producers + consumers);
        LatencyHistogram produceLatency = new LatencyHistogram(produceRequests + 16);
        LatencyHistogram pollLatency = new LatencyHistogram(200_000);
        Set<String> acked = ConcurrentHashMap.newKeySet();
        Set<String> seen = ConcurrentHashMap.newKeySet();
        AtomicInteger sent = new AtomicInteger();
        AtomicInteger polls = new AtomicInteger();
        AtomicInteger commits = new AtomicInteger();
        AtomicInteger consumed = new AtomicInteger();
        AtomicInteger redelivered = new AtomicInteger();
        AtomicInteger errors = new AtomicInteger();
        AtomicReference<String> firstError = new AtomicReference<>();
        AtomicBoolean producing = new AtomicBoolean(true);
        List<String> problems = new ArrayList<>();
        try {
            check(send(http, "POST", base + "/topics", "{\"name\":\"loadtest\",\"partitions\":12,"
                    + "\"replicationFactor\":3,\"minInsyncReplicas\":2}"), 201, "create topic", errors, firstError);
            long start = System.nanoTime();
            List<Future<?>> futures = new ArrayList<>();
            for (int c = 0; c < consumers; c++) {
                futures.add(pool.submit(() -> {
                    String member = null;
                    try {
                        HttpResponse<String> j = send(http, "POST", base + "/groups/lt/members",
                                "{\"topics\":[\"loadtest\"]}");
                        check(j, 201, "join", errors, firstError);
                        member = (String) Json.parseObject(j.body()).get("memberId");
                        long deadline = System.nanoTime() + 60_000_000_000L;
                        while (System.nanoTime() < deadline && (producing.get() || seen.size() < acked.size())) {
                            long t0 = System.nanoTime();
                            HttpResponse<String> r = send(http, "POST", base + "/groups/lt/members/" + member
                                    + "/poll", "{\"max\":500}");
                            pollLatency.record((System.nanoTime() - t0) / 1000);
                            polls.incrementAndGet();
                            if (!check(r, 200, "poll", errors, firstError)) {
                                break;
                            }
                            List<?> recs = (List<?>) Json.parseObject(r.body()).get("records");
                            for (Object o : recs) {
                                Map<?, ?> rec = (Map<?, ?>) o;
                                consumed.incrementAndGet();
                                if (!seen.add(rec.get("key") + "/" + seq((String) rec.get("value")))) {
                                    redelivered.incrementAndGet();
                                }
                            }
                            if (!recs.isEmpty()) {
                                check(send(http, "POST", base + "/groups/lt/members/" + member + "/commit", "{}"),
                                        200, "commit", errors, firstError);
                                commits.incrementAndGet();
                            } else {
                                Thread.sleep(2);
                            }
                        }
                    } catch (Exception e) {
                        fail(errors, firstError, e.toString());
                    }
                    return null;
                }));
            }
            for (int c = 0; c < producers; c++) {
                int client = c;
                int share = produceRequests / producers + (c < produceRequests % producers ? 1 : 0);
                futures.add(pool.submit(() -> {
                    Map<String, Integer> nextSeq = new HashMap<>();
                    for (int i = 0; i < share; i++) {
                        int n = sent.incrementAndGet();
                        if (n == produceRequests / 3) {
                            check(send(http, "POST", base + "/brokers/2/crash", ""), 200, "crash", errors, firstError);
                        } else if (n == 2 * produceRequests / 3) {
                            check(send(http, "POST", base + "/brokers/2/restart", ""), 200, "restart", errors,
                                    firstError);
                        }
                        StringBuilder body = new StringBuilder("{\"acks\":\"all\",\"records\":[");
                        List<String> ids = new ArrayList<>();
                        for (int r = 0; r < 10; r++) {
                            String key = "c" + client + "-k" + ((i * 10 + r) % 50);
                            int seq = nextSeq.merge(key, 1, Integer::sum);
                            ids.add(key + "/" + seq);
                            body.append(r == 0 ? "" : ",").append("{\"key\":\"").append(key)
                                    .append("\",\"value\":\"{\\\"seq\\\":").append(seq).append("}\"}");
                        }
                        body.append("]}");
                        long t0 = System.nanoTime();
                        try {
                            HttpResponse<String> resp = send(http, "POST", base + "/topics/loadtest/produce",
                                    body.toString());
                            if (check(resp, 200, "produce", errors, firstError)) {
                                acked.addAll(ids);
                            }
                        } catch (Exception e) {
                            fail(errors, firstError, e.toString());
                        }
                        produceLatency.record((System.nanoTime() - t0) / 1000);
                    }
                    return null;
                }));
            }
            for (int i = consumers; i < futures.size(); i++) {
                futures.get(i).get();
            }
            producing.set(false);
            for (int i = 0; i < consumers; i++) {
                futures.get(i).get();
            }
            double seconds = (System.nanoTime() - start) / 1e9;
            if (errors.get() > 0) {
                problems.add(errors.get() + " requests failed (first: " + firstError.get() + ")");
            }
            Set<String> missing = new java.util.HashSet<>(acked);
            missing.removeAll(seen);
            if (!missing.isEmpty()) {
                problems.add(missing.size() + " acknowledged records were never consumed");
            }
            checkLog(http, base, problems);
            Map<String, Object> group = Json.parseObject(send(http, "GET", base + "/groups/lt", null).body());
            if (((Number) group.get("totalLag")).longValue() != 0) {
                problems.add("group lag is " + group.get("totalLag") + " at the end, expected 0");
            }
            String metrics = send(http, "GET", base + "/metrics", null).body();
            String line = "kafka_records_produced_total{topic=\"loadtest\",acks=\"all\"} ";
            long counted = metrics.lines().filter(l -> l.startsWith(line))
                    .mapToLong(l -> (long) Double.parseDouble(l.substring(line.length()))).sum();
            if (counted != acked.size()) {
                problems.add("metrics count " + counted + " produced records, clients saw " + acked.size() + " acks");
            }
            int total = sent.get() + polls.get() + commits.get();
            return new Result(sent.get(), acked.size(), polls.get(), commits.get(), errors.get(), seconds,
                    total / seconds, acked.size() / seconds, produceLatency.percentileMicros(0.50) / 1000.0,
                    produceLatency.percentileMicros(0.95) / 1000.0, produceLatency.percentileMicros(0.99) / 1000.0,
                    pollLatency.percentileMicros(0.99) / 1000.0, consumed.get(), redelivered.get(), problems);
        } finally {
            pool.shutdownNow();
            app.stop();
        }
    }

    /** Reads every partition back and checks that each key's sequence numbers only go up. */
    private static void checkLog(HttpClient http, String base, List<String> problems) throws Exception {
        Map<String, Integer> last = new HashMap<>();
        int disorder = 0;
        for (int p = 0; p < 12; p++) {
            long offset = 0;
            while (true) {
                Map<String, Object> page = Json.parseObject(send(http, "GET", base + "/topics/loadtest/partitions/"
                        + p + "/records?offset=" + offset + "&max=1000", null).body());
                List<?> recs = (List<?>) page.get("records");
                if (recs == null || recs.isEmpty()) {
                    break;
                }
                for (Object o : recs) {
                    Map<?, ?> rec = (Map<?, ?>) o;
                    int seq = seq((String) rec.get("value"));
                    Integer prev = last.put((String) rec.get("key"), seq);
                    if (prev != null && seq <= prev) {
                        disorder++;
                    }
                    offset = ((Number) rec.get("offset")).longValue() + 1;
                }
            }
        }
        if (disorder > 0) {
            problems.add(disorder + " records are out of order for their key in the log");
        }
    }

    private static int seq(String value) {
        return Integer.parseInt(value.substring(value.indexOf(':') + 1, value.indexOf('}')));
    }

    private static boolean check(HttpResponse<String> r, int expected, String what, AtomicInteger errors,
                                 AtomicReference<String> first) {
        if (r.statusCode() != expected) {
            fail(errors, first, what + " HTTP " + r.statusCode() + " " + r.body());
            return false;
        }
        return true;
    }

    private static void fail(AtomicInteger errors, AtomicReference<String> first, String message) {
        errors.incrementAndGet();
        first.compareAndSet(null, message);
    }

    private static HttpResponse<String> send(HttpClient http, String method, String url, String body)
            throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(10));
        b = body == null ? b.method(method, HttpRequest.BodyPublishers.noBody())
                : b.method(method, HttpRequest.BodyPublishers.ofString(body)).header("Content-Type",
                "application/json");
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }
}
