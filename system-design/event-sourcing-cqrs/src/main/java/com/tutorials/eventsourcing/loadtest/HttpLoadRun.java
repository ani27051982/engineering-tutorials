package com.tutorials.eventsourcing.loadtest;

import com.tutorials.eventsourcing.ScaledBankApplication;
import com.tutorials.eventsourcing.http.BankHttpServer;
import com.tutorials.eventsourcing.http.Json;
import com.tutorials.eventsourcing.metrics.LatencyHistogram;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * A short load run against the real HTTP server of {@link ScaledBankApplication} (4
 * partitions, asynchronous read model) on a free port. N client threads send deposits
 * (60%), withdrawals (20%) and read-your-writes queries (20%: {@code GET} with the
 * {@code minPosition} of the client's own last command) over 500 accounts.
 *
 * <p>Speed depends on the machine and is only printed. Correctness is checked: no errors,
 * every read-your-writes query saw at least the client's own write, every balance in the
 * read model equals the sum of the client-side amounts, and the server's
 * {@code /metrics} command counters agree with the client's counts.
 *
 * @author Animesh Kumar Dubey
 */
public final class HttpLoadRun {

    /** Accounts used by the run. */
    static final int ACCOUNTS = 500;
    /** Opening balance of every account, large enough that no withdrawal is refused. */
    static final long OPENING = 10_000_000;

    /**
     * Outcome of a run.
     *
     * @param requests       requests sent (setup and final checks excluded)
     * @param commands       deposit and withdrawal requests
     * @param queries        read-your-writes queries
     * @param errors         non-2xx answers or exceptions
     * @param seconds        wall-clock duration
     * @param requestsPerSec requests per second
     * @param p50Ms          median latency seen by the clients
     * @param p95Ms          95th percentile
     * @param p99Ms          99th percentile
     * @param problems       failed correctness checks (empty when all is well)
     */
    public record Result(int requests, int commands, int queries, int errors, double seconds, double requestsPerSec,
                         double p50Ms, double p95Ms, double p99Ms, List<String> problems) {
    }

    private HttpLoadRun() {
    }

    /**
     * Runs the load.
     *
     * @param clients  concurrent client threads, at most {@link BankHttpServer#MAX_WAITING_READS}: each one may
     *                 wait for its own write, and the server turns further waiting reads away
     * @param requests total requests
     * @return the outcome
     * @throws Exception if the server cannot start
     */
    public static Result run(int clients, int requests) throws Exception {
        if (clients < 1 || clients > BankHttpServer.MAX_WAITING_READS) {
            throw new IllegalArgumentException("clients must be between 1 and " + BankHttpServer.MAX_WAITING_READS);
        }
        ScaledBankApplication app = ScaledBankApplication.create(Clock.systemUTC(), 10, 4);
        app.startWorker();
        BankHttpServer server = app.httpServer(0, line -> { });
        server.start();
        String base = "http://127.0.0.1:" + server.port();
        HttpClient http = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY)
                .connectTimeout(Duration.ofSeconds(5)).build();
        ExecutorService pool = Executors.newFixedThreadPool(clients);
        LatencyHistogram latency = new LatencyHistogram(requests + 16);
        Map<String, AtomicLong> expected = new ConcurrentHashMap<>();
        AtomicInteger deposits = new AtomicInteger();
        AtomicInteger withdrawals = new AtomicInteger();
        AtomicInteger queries = new AtomicInteger();
        AtomicInteger errors = new AtomicInteger();
        AtomicInteger staleOwnReads = new AtomicInteger();
        AtomicLong maxPosition = new AtomicLong();
        AtomicReference<String> firstError = new AtomicReference<>();
        List<String> problems = new ArrayList<>();
        try {
            for (int a = 0; a < ACCOUNTS; a++) {
                String id = "acc-" + a;
                call(http, "POST", base + "/accounts", "{\"accountId\":\"" + id + "\",\"owner\":\"o" + a + "\"}");
                call(http, "POST", base + "/accounts/" + id + "/deposits", "{\"amountCents\":" + OPENING + "}");
                expected.put(id, new AtomicLong(OPENING));
            }
            long start = System.nanoTime();
            List<Future<?>> futures = new ArrayList<>();
            for (int c = 0; c < clients; c++) {
                int client = c;
                int share = requests / clients + (c < requests % clients ? 1 : 0);
                futures.add(pool.submit(() -> {
                    String lastAccount = null;
                    long lastPosition = 0;
                    long lastVersion = 0;
                    for (int i = 0; i < share; i++) {
                        int kind = i % 5; // 0,1,2 deposit; 3 withdrawal; 4 read-your-writes query
                        String account = "acc-" + Math.floorMod(client * 7_919 + i * 31, ACCOUNTS);
                        long amount = 100 + Math.floorMod(client * 131 + i * 17, 900);
                        long t0 = System.nanoTime();
                        try {
                            if (kind == 4 && lastAccount != null) {
                                HttpResponse<String> r = send(http, "GET", base + "/accounts/" + lastAccount
                                        + "?minPosition=" + lastPosition + "&timeoutMs=5000", null);
                                queries.incrementAndGet();
                                if (r.statusCode() != 200) {
                                    fail(errors, firstError, "query HTTP " + r.statusCode() + " " + r.body());
                                } else if ((Long) Json.parseObject(r.body()).get("version") < lastVersion) {
                                    staleOwnReads.incrementAndGet();
                                }
                            } else {
                                boolean withdraw = kind == 3;
                                HttpResponse<String> r = send(http, "POST", base + "/accounts/" + account
                                        + (withdraw ? "/withdrawals" : "/deposits"), "{\"amountCents\":" + amount + "}");
                                (withdraw ? withdrawals : deposits).incrementAndGet();
                                if (r.statusCode() != 200) {
                                    fail(errors, firstError, "command HTTP " + r.statusCode() + " " + r.body());
                                } else {
                                    expected.get(account).addAndGet(withdraw ? -amount : amount);
                                    Map<String, Object> body = Json.parseObject(r.body().replaceAll(
                                            ",\"events\":\\[[^]]*]", ""));
                                    lastAccount = account;
                                    lastPosition = (Long) body.get("position");
                                    lastVersion = (Long) body.get("version");
                                    maxPosition.accumulateAndGet(lastPosition, Math::max);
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
            if (staleOwnReads.get() > 0) {
                problems.add(staleOwnReads.get() + " read-your-writes queries did not see the client's own write");
            }
            // Every balance, once the read model reached the last write.
            for (Map.Entry<String, AtomicLong> e : expected.entrySet()) {
                HttpResponse<String> r = send(http, "GET", base + "/accounts/" + e.getKey() + "?minPosition="
                        + maxPosition.get() + "&timeoutMs=10000", null);
                long balance = r.statusCode() == 200 ? (Long) Json.parseObject(r.body()).get("balanceCents") : -1;
                if (balance != e.getValue().get()) {
                    problems.add(e.getKey() + ": read model balance " + balance + ", expected " + e.getValue().get());
                    break;
                }
            }
            String scrape = send(http, "GET", base + "/metrics", null).body();
            for (String line : List.of(
                    "es_commands_total{type=\"deposit\",result=\"ok\"} " + (deposits.get() + ACCOUNTS),
                    "es_commands_total{type=\"withdraw\",result=\"ok\"} " + withdrawals.get(),
                    "es_events_appended_total " + (2L * ACCOUNTS + deposits.get() + withdrawals.get()))) {
                if (!scrape.contains(line + "\n")) {
                    problems.add("/metrics does not report " + line);
                }
            }
            int total = deposits.get() + withdrawals.get() + queries.get();
            return new Result(total, deposits.get() + withdrawals.get(), queries.get(), errors.get(), seconds,
                    total / seconds, latency.percentileMicros(0.50) / 1000.0,
                    latency.percentileMicros(0.95) / 1000.0, latency.percentileMicros(0.99) / 1000.0, problems);
        } finally {
            pool.shutdownNow();
            server.stop();
            app.close();
        }
    }

    private static void fail(AtomicInteger errors, AtomicReference<String> first, String what) {
        errors.incrementAndGet();
        first.compareAndSet(null, what);
    }

    private static void call(HttpClient http, String method, String url, String body) throws Exception {
        HttpResponse<String> r = send(http, method, url, body);
        if (r.statusCode() / 100 != 2) {
            throw new IllegalStateException(method + " " + url + " -> " + r.statusCode() + " " + r.body());
        }
    }

    private static HttpResponse<String> send(HttpClient http, String method, String url, String body)
            throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(15));
        b.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }
}
