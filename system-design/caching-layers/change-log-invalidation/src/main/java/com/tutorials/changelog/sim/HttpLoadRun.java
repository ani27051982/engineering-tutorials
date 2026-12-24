package com.tutorials.changelog.sim;

import com.tutorials.changelog.CatalogService;
import com.tutorials.changelog.http.CatalogHttpServer;
import com.tutorials.changelog.metrics.LatencyHistogram;
import com.tutorials.changelog.support.Pause;
import com.tutorials.changelog.support.TimeSource;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * A short run against the real service on a free port. Clients read and write the same few keys,
 * every write leaves its cache keys to the invalidator, and the invalidator is killed and
 * restarted in the middle. Afterwards no cached key may differ from the database, and the
 * metrics must agree with what the clients did. Speed is printed and never checked.
 *
 * @author Animesh Kumar Dubey
 */
public final class HttpLoadRun {

    /**
     * What happened.
     *
     * @param reads      GET requests
     * @param writes     PUT requests
     * @param seconds    how long they took
     * @param p50Ms      median latency
     * @param p99Ms      99th percentile
     * @param staleReads stale answers the service saw while the invalidator was behind
     * @param problems   failed checks; empty when all is well
     */
    public record Result(int reads, int writes, double seconds, double p50Ms, double p99Ms, String staleReads,
                         List<String> problems) {

        /** @return a few lines for the terminal */
        public String describe() {
            return String.format(Locale.ROOT, "(b) Real HTTP, 8 clients, port 0 (depends on the machine, only printed)%n"
                            + "    %d GET and %d PUT in %.2f s = %.0f requests/s, p50 %.2f ms, p99 %.2f ms%n"
                            + "    the invalidator was killed and restarted on the way; stale reads meanwhile: %s%n"
                            + "    checks (all answers 200, no stale key at the end, metrics agree): %s%n",
                    reads, writes, seconds, (reads + writes) / seconds, p50Ms, p99Ms, staleReads,
                    problems.isEmpty() ? "OK" : "FAILED " + problems);
        }

        /** Throws when a check failed, so that {@code make} fails too. */
        public void requireOk() {
            if (!problems.isEmpty()) {
                throw new IllegalStateException("the HTTP run failed its checks: " + problems);
            }
        }
    }

    private final HttpClient http = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).build();
    private final LatencyHistogram latency = new LatencyHistogram(1 << 16);
    private final String base;

    private HttpLoadRun(int port) {
        this.base = "http://127.0.0.1:" + port;
    }

    /**
     * Runs the load.
     *
     * @param clients  client threads
     * @param requests requests per run, one PUT for every three GETs
     * @return the outcome
     * @throws Exception if the server cannot start or a request cannot be sent
     */
    public static Result run(int clients, int requests) throws Exception {
        try (CatalogService service = new CatalogService(CatalogService.Config.standard(), TimeSource.system(),
                Pause.real(), line -> { })) {
            CatalogHttpServer server = new CatalogHttpServer(0, service, line -> { });
            service.start();
            server.start();
            try {
                return new HttpLoadRun(server.port()).load(clients, requests / clients);
            } finally {
                server.stop();
            }
        }
    }

    private Result load(int clients, int each) throws Exception {
        List<String> problems = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            call("PUT", "/items/k" + i, "{\"value\":\"start\",\"category\":\"c" + i % 4 + "\"}");
        }
        ExecutorService pool = Executors.newFixedThreadPool(clients);
        long began = System.nanoTime();
        List<Future<Integer>> work = new ArrayList<>();
        for (int c = 0; c < clients; c++) {
            int client = c;
            work.add(pool.submit(() -> client(client, each)));
        }
        call("POST", "/admin/invalidator/stop", "");
        Thread.sleep(50);
        call("POST", "/admin/invalidator/start", "");
        int notOk = 0;
        for (Future<Integer> w : work) {
            notOk += w.get();
        }
        double seconds = (System.nanoTime() - began) / 1e9;
        pool.shutdown();
        int writes = clients * ((each + 3) / 4);
        check(problems, notOk == 0, notOk + " answers were not 200");
        check(problems, call("POST", "/admin/drain", "").body().contains("true"), "the log was not settled");
        String cached = call("GET", "/check", "").body();
        check(problems, cached.contains("\"staleKeys\":[]"), "stale keys: " + cached);
        String metrics = call("GET", "/metrics", "").body();
        check(problems, metrics.contains("\ndb_writes_total " + (writes + 40) + "\n"), "writes in /metrics differ");
        check(problems, metrics.contains("\ninvalidator_log_lag_records 0\n"), "lag in /metrics is not 0");
        String stale = metrics.replaceAll("(?s).*\ncatalog_stale_reads_total (\\d+)\n.*", "$1");
        return new Result(clients * each - writes, writes, seconds, latency.percentile(0.5) / 1_000.0,
                latency.percentile(0.99) / 1_000.0, stale, problems);
    }

    private static void check(List<String> problems, boolean ok, String otherwise) {
        if (!ok) {
            problems.add(otherwise);
        }
    }

    private int client(int client, int each) throws Exception {
        int notOk = 0;
        for (int i = 0; i < each; i++) {
            int item = (client * 7 + i * 3) % 40;
            long t0 = System.nanoTime();
            HttpResponse<String> r = i % 4 == 0
                    ? call("PUT", "/items/k" + item + "?delete=log", "{\"value\":\"" + client + "-" + i + "\"}")
                    : call("GET", i % 4 == 1 ? "/categories/c" + item % 4 : "/items/k" + item, "");
            latency.record((System.nanoTime() - t0) / 1_000);
            notOk += r.statusCode() == 200 ? 0 : 1;
        }
        return notOk;
    }

    private HttpResponse<String> call(String method, String path, String body) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(base + path))
                .method(method, HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
    }
}
