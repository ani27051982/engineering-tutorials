// Author: Animesh Kumar Dubey
package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.pool.PoolApplication;
import com.tutorials.pool.http.Json;
import com.tutorials.pool.system.PoolSystem;
import java.net.Socket;
import java.net.SocketException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The HTTP API on a free port, driven in real time. A fresh service per test, so the
 * failover and leak tests do not disturb the others.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class HttpApiTest {

    private PoolApplication.Running app;
    private String base;
    private final List<String> logs = new CopyOnWriteArrayList<>();
    private final HttpClient http = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY)
            .connectTimeout(Duration.ofSeconds(5)).build();

    @BeforeEach
    void start() throws Exception {
        PoolSystem.Settings s = new PoolSystem.Settings();
        s.leakThresholdMicros = 300_000; // short, so the leak test is quick
        app = PoolApplication.start(0, s, logs::add);
        base = "http://127.0.0.1:" + app.server().port();
    }

    @AfterEach
    void stop() {
        app.stop();
    }

    private HttpResponse<String> call(String method, String path, String body, String requestId) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(15));
        if (requestId != null) {
            b.header("X-Request-Id", requestId);
        }
        b.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> call(String method, String path, String body) throws Exception {
        return call(method, path, body, null);
    }

    private static Map<String, Object> json(HttpResponse<String> r) {
        return Json.parseObject(r.body());
    }

    @Test
    void healthAnswers() throws Exception {
        HttpResponse<String> r = call("GET", "/health", null);
        assertEquals(200, r.statusCode());
        assertTrue(r.headers().firstValue("X-Request-Id").orElse("").startsWith("req-"));
    }

    @Test
    void writeThenReadYourOwnWrite() throws Exception {
        HttpResponse<String> w = call("POST", "/orders", "{\"user\":\"alice\",\"item\":\"book\"}", "abc-1");
        assertEquals(201, w.statusCode(), w.body());
        assertEquals("abc-1", w.headers().firstValue("X-Request-Id").orElse(""));
        Map<String, Object> v = json(w);
        assertEquals("alice", v.get("user"));
        assertTrue(((Long) v.get("lsn")) >= 1);
        HttpResponse<String> r = call("GET", "/orders/alice", null);
        assertEquals(200, r.statusCode(), r.body());
        Map<String, Object> rv = json(r);
        assertEquals(List.of("book"), rv.get("rows"));
        assertEquals(false, rv.get("stale"));
        assertTrue(logged(l -> l.contains("\"requestId\":\"abc-1\"") && l.contains("\"status\":201")),
                "one JSON log line per request, with the request id");
    }

    @Test
    void readFromTheReplicaRightAfterAWriteCanBeStaleButPrimaryNever() throws Exception {
        PoolSystem sys = app.system();
        // Write and read inside one critical section, so the replica (20 ms behind) cannot catch up.
        String[] roles = new String[2];
        boolean[] stale = new boolean[2];
        synchronized (sys) {
            sys.placeOrder("bob", "pen", "t1", o -> {
                sys.orders("bob", com.tutorials.pool.routing.ShardRouter.ReadMode.REPLICA, "t2", r -> {
                    roles[0] = r.role();
                    stale[0] = r.stale();
                });
                sys.orders("bob", com.tutorials.pool.routing.ShardRouter.ReadMode.READ_YOUR_WRITES, "t3", r -> {
                    roles[1] = r.role();
                    stale[1] = r.stale();
                });
            });
            sys.notifyAll();
            long deadline = System.currentTimeMillis() + 5_000;
            while (roles[1] == null && System.currentTimeMillis() < deadline) {
                sys.wait(50);
            }
        }
        assertEquals("replica", roles[0]);
        assertTrue(stale[0], "the replica had not applied bob's write yet");
        assertEquals("primary", roles[1]);
        assertFalse(stale[1]);
        HttpResponse<String> bad = call("GET", "/orders/bob?read=sometimes", null);
        assertEquals(400, bad.statusCode());
    }

    @Test
    void metricsExposePoolsAndDatabases() throws Exception {
        call("POST", "/orders", "{\"user\":\"carol\",\"item\":\"cup\"}");
        String t = metricsOnce(x -> x.contains("http_requests_total{route=\"POST /orders\"")
                && x.contains("db_connections{server=\"s0-replica\"} 10"));
        assertTrue(t.contains("# TYPE pool_connections gauge"), t);
        assertTrue(t.contains("pool_connections{pool=\"s0-primary\",server=\"s0-primary\",state=\"idle\"} "), t);
        assertTrue(t.contains("pool_pending{pool=\"reports\",server=\"s0-replica\"} 0"), t);
        assertTrue(t.contains("pool_acquire_timeouts_total{pool=\"s1-primary\",server=\"s1-primary\"} 0"), t);
        assertTrue(t.contains("pool_connections_created_total{pool=\"reports\",server=\"s0-replica\"} 2"), t);
        assertTrue(t.contains("pool_acquire_wait_quantile_seconds{pool=\"s0-primary\",server=\"s0-primary\","
                + "quantile=\"0.99\"}"), t);
        assertTrue(t.contains("db_connections{server=\"s0-replica\"} 10"), t); // 8 checkout + 2 reports
        assertTrue(t.contains("http_requests_total{route=\"POST /orders\",status=\"201\"} 1"), t);
    }

    @Test
    void poolsViewListsEveryPool() throws Exception {
        HttpResponse<String> r = call("GET", "/pools", null);
        assertEquals(200, r.statusCode());
        Object v = Json.parse(r.body());
        assertEquals(5, ((List<?>) v).size());
        assertTrue(r.body().contains("\"pool\":\"reports\""));
    }

    @Test
    void failoverIsAbsorbedByFlushAndRetry() throws Exception {
        call("POST", "/orders", "{\"user\":\"dave\",\"item\":\"a\"}");
        int shard = ((Long) json(call("POST", "/orders", "{\"user\":\"dave\",\"item\":\"b\"}")).get("shard")).intValue();
        HttpResponse<String> f = call("POST", "/admin/failover", "{\"shard\":" + shard + ",\"downMs\":0}");
        assertEquals(200, f.statusCode(), f.body());
        HttpResponse<String> w = call("POST", "/orders", "{\"user\":\"dave\",\"item\":\"c\"}");
        assertEquals(201, w.statusCode(), w.body());
        assertEquals(2L, json(w).get("attempts"), "the first try hit a stale connection, the retry a fresh one");
        assertTrue(logs.stream().anyMatch(l -> l.contains("\"msg\":\"pool flushed\"")));
        HttpResponse<String> r = call("GET", "/orders/dave?read=primary", null);
        assertEquals(List.of("a", "b", "c"), json(r).get("rows"));
    }

    @Test
    void heldConnectionIsReportedAsALeakWithItsOriginAndRequestId() throws Exception {
        HttpResponse<String> r = call("POST", "/admin/leak", "{\"holdMs\":600}", "leak-1");
        assertEquals(202, r.statusCode(), r.body());
        assertTrue(json(r).get("origin").toString().contains("PoolHttpServer.admin"));
        long deadline = System.currentTimeMillis() + 5_000;
        while (System.currentTimeMillis() < deadline
                && logs.stream().noneMatch(l -> l.contains("previously reported leaked connection returned"))) {
            Thread.sleep(50);
        }
        assertTrue(logs.stream().anyMatch(l -> l.contains("\"msg\":\"connection leak suspected\"")
                && l.contains("\"requestId\":\"leak-1\"") && l.contains("PoolHttpServer.admin")), logs.toString());
        assertTrue(logs.stream().anyMatch(l -> l.contains("previously reported leaked connection returned")));
        assertTrue(call("GET", "/metrics", null).body()
                .contains("pool_leaks_suspected_total{pool=\"reports\",server=\"s0-replica\"} 1"));
    }

    @Test
    void reportsPoolFullAnswers503WithRetryAfter() throws Exception {
        assertEquals(202, call("POST", "/admin/leak", "{\"holdMs\":3000}").statusCode());
        assertEquals(202, call("POST", "/admin/leak", "{\"holdMs\":3000}").statusCode());
        HttpResponse<String> r = call("GET", "/reports", null);
        assertEquals(503, r.statusCode(), r.body());
        assertEquals("1", r.headers().firstValue("Retry-After").orElse(""));
        assertEquals("ACQUIRE_TIMEOUT", json(r).get("error"));
        HttpResponse<String> ok = call("POST", "/orders", "{\"user\":\"erin\",\"item\":\"x\"}");
        assertEquals(201, ok.statusCode(), "the checkout pools are separate (bulkhead)");
    }

    @Test
    void badInputIsRejected() throws Exception {
        assertEquals(400, call("POST", "/orders", "{\"user\":\"has space\",\"item\":\"x\"}").statusCode());
        assertEquals(400, call("POST", "/orders", "{\"user\":\"u\"}").statusCode());
        assertEquals(405, call("DELETE", "/orders/u", null).statusCode());
        assertEquals(404, call("GET", "/nothing", null).statusCode());
        assertEquals(400, call("POST", "/admin/failover", "{\"shard\":9}").statusCode());
    }

    @Test
    void bugEveryUnknownPathAddedAMetricSeries() throws Exception {
        for (int i = 0; i < 300; i++) {
            assertEquals(404, call("GET", "/nothing-" + i, null).statusCode());
        }
        assertEquals(405, call("BREW", "/orders", null).statusCode());
        String other = "http_requests_total{route=\"other\",status=\"404\"} 300";
        String text = metricsOnce(t -> t.contains(other));
        long routes = text.lines().filter(l -> l.startsWith("http_request_seconds_count{")).count();
        assertTrue(routes <= 2, "300 unknown paths and an odd method share one series, got " + routes);
        assertTrue(text.contains(other), text);
        assertEquals(404, call("GET", "/health/deeper", null).statusCode(), "below a route is not the route");
    }

    /** Waits for a log line: the server writes the request's line just after its answer. */
    private boolean logged(java.util.function.Predicate<String> line) throws InterruptedException {
        for (long until = System.nanoTime() + 10_000_000_000L; System.nanoTime() < until; Thread.sleep(10)) {
            if (logs.stream().anyMatch(line)) {
                return true;
            }
        }
        return false;
    }

    /** Scrapes until the condition holds: a request is counted just after its answer went out. */
    private String metricsOnce(java.util.function.Predicate<String> ready) throws Exception {
        String text = "";
        for (long until = System.nanoTime() + 10_000_000_000L; System.nanoTime() < until; Thread.sleep(20)) {
            text = call("GET", "/metrics", null).body();
            if (ready.test(text)) {
                break;
            }
        }
        return text;
    }

    @Test
    void bugUnexpectedExceptionClosedTheConnectionWithoutAnAnswer() throws Exception {
        synchronized (app.system()) {
            app.system().pools().add(null); // makes every view of the pools fail
        }
        HttpResponse<String> r = call("GET", "/pools", null, "broken-1");
        assertEquals(500, r.statusCode());
        assertEquals("internal error", json(r).get("error"));
        assertTrue(logged(l -> l.contains("\"requestId\":\"broken-1\"") && l.contains("NullPointerException")),
                logs.toString());
        assertEquals(200, call("GET", "/health", null).statusCode());
    }

    @Test
    void bugUnfinishedBodiesHeldEveryHandlerThread() throws Exception {
        List<Socket> slow = new ArrayList<>();
        try {
            for (int i = 0; i < 32; i++) { // as many as the server has handler threads
                Socket socket = new Socket("127.0.0.1", app.server().port());
                socket.getOutputStream().write("POST /orders HTTP/1.1\r\nHost: x\r\nContent-Length: 50\r\n\r\n{"
                        .getBytes(StandardCharsets.US_ASCII));
                slow.add(socket);
            }
            for (Socket socket : slow) {
                socket.setSoTimeout(60_000);
                try {
                    assertEquals(-1, socket.getInputStream().read(), "the server gives up on the unfinished request");
                } catch (SocketException reset) {
                    // a reset is the other way to be cut off; a SocketTimeoutException fails the test
                }
            }
            assertEquals(200, call("GET", "/health", null).statusCode());
        } finally {
            for (Socket socket : slow) {
                socket.close();
            }
        }
    }

    @Test
    void bugPathOfManySlashesKeptAHandlerThreadBusy() throws Exception {
        long started = System.nanoTime();
        try (Socket socket = new Socket("127.0.0.1", app.server().port())) {
            socket.setSoTimeout(60_000);
            socket.getOutputStream().write(("GET /x" + "/".repeat(60_000) + "y HTTP/1.1\r\nHost: x\r\n"
                    + "Connection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            String answer = new String(socket.getInputStream().readNBytes(12), StandardCharsets.US_ASCII);
            assertEquals("HTTP/1.1 404", answer);
        }
        long seconds = (System.nanoTime() - started) / 1_000_000_000;
        assertTrue(seconds < 5, "answered after " + seconds + " s; a quadratic pattern needs far longer");
        assertEquals(200, call("GET", "/health///", null).statusCode(), "slashes at the end do not matter");
    }

    @Test
    void bugClientCouldSendOneOfTheServersOwnRequestIds() throws Exception {
        String own = call("GET", "/health", null).headers().firstValue("X-Request-Id").orElse("");
        HttpResponse<String> r = call("GET", "/health", null, own);
        assertNotEquals(own, r.headers().firstValue("X-Request-Id").orElse(""), "two requests, two ids");
        assertEquals("req-37", call("GET", "/health", null, "req-37").headers().firstValue("X-Request-Id").orElse(""));
    }
}
