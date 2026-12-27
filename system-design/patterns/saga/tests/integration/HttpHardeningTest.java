package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.saga.SagaApplication;
import com.tutorials.saga.http.Json;
import java.io.IOException;
import java.net.Socket;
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
 * Requests that a careless or hostile client sends: wrong types, numbers out of range, huge
 * bodies, made-up paths, and more waiting orders than the server has threads. Each test has
 * a server of its own on a free port, because some of them leave sagas that never end.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class HttpHardeningTest {

    private SagaApplication.Running app;
    private final List<String> logs = new CopyOnWriteArrayList<>();
    private final HttpClient http = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY)
            .connectTimeout(Duration.ofSeconds(5)).build();

    @BeforeEach
    void start() throws IOException {
        app = SagaApplication.start(0, SagaApplication.demoConfig(), line -> {
            logs.add(line);
            if (line.contains("\"orderId\":\"boom\"")) {
                throw new UnsupportedOperationException("the log is broken");
            }
        });
    }

    @AfterEach
    void stop() {
        app.stop();
    }

    private HttpRequest request(String method, String path, String body) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + app.server().port() + path))
                .timeout(Duration.ofSeconds(10))
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(body))
                .build();
    }

    private HttpResponse<String> call(String method, String path, String body) throws Exception {
        return http.send(request(method, path, body), HttpResponse.BodyHandlers.ofString());
    }

    private int sagas() {
        synchronized (app.system()) {
            return app.system().allSagas().size();
        }
    }

    @Test
    void aGeneratedOrderIdNeverMeetsAnIdAClientChose() throws Exception {
        String details = "\"sku\":\"sku-1\",\"qty\":2,\"amountMinor\":2500";
        for (int i = 1; i <= 3; i++) {
            assertEquals(201, call("POST", "/orders", "{\"orderId\":\"o-" + i + "\"," + details + "}").statusCode());
        }
        HttpResponse<String> first = call("POST", "/orders", "{" + details + "}");
        HttpResponse<String> second = call("POST", "/orders", "{" + details + "}");
        assertEquals(201, first.statusCode(), first.body());
        assertEquals(201, second.statusCode(), second.body());
        assertNotEquals(Json.parseObject(first.body()).get("orderId"), Json.parseObject(second.body()).get("orderId"));
        assertEquals(5, sagas(), "every new order has a saga of its own");
    }

    @Test
    void fieldsOfTheWrongTypeOrOutOfRangeAreRefusedAndStartNothing() throws Exception {
        for (String field : List.of("\"orderId\":12345", "\"orderId\":\"\"", "\"mode\":5", "\"wait\":\"false\"",
                "\"qty\":0", "\"qty\":-1", "\"qty\":4294967297", "\"qty\":1.5", "\"waitMs\":\"1\"")) {
            HttpResponse<String> r = call("POST", "/orders", "{\"sku\":\"sku-1\",\"amountMinor\":5000," + field + "}");
            assertEquals(400, r.statusCode(), field + " " + r.body());
            assertTrue(Json.parseObject(r.body()).containsKey("error"), r.body());
        }
        assertEquals(0, sagas());
    }

    @Test
    void aBodyOver64KilobytesAnswers413() throws Exception {
        String order = "{\"orderId\":\"big\",\"sku\":\"sku-1\",\"amountMinor\":100}";
        assertEquals(413, call("POST", "/orders", " ".repeat(64 * 1024) + order).statusCode());
        assertEquals(0, sagas());
        assertEquals(201, call("POST", "/orders", " ".repeat(60 * 1024) + order).statusCode());
    }

    @Test
    void unknownPathsAndMethodsShareOneMetricSeries() throws Exception {
        for (int i = 0; i < 300; i++) {
            assertEquals(404, call("GET", "/made-up-" + i, null).statusCode());
        }
        assertEquals(404, call("GET", "/orders/o-1/x/y", null).statusCode());
        assertEquals(404, call("BREW", "/orders", null).statusCode());
        String scrape = call("GET", "/metrics", null).body();
        List<String> series = scrape.lines().filter(l -> l.startsWith("saga_http_requests_total{")).toList();
        // The line of the last request may still be missing: it is counted after the answer is sent.
        assertEquals(1, series.size(), String.join("\n", series));
        assertTrue(series.get(0).contains("route=\"other\""), series.get(0));
    }

    @Test
    void ordersThatWaitDoNotUseUpTheThreadsOfOtherRequests() throws Exception {
        for (int i = 0; i < 16; i++) {
            http.sendAsync(request("POST", "/orders", poison("w-" + i, 30_000)), HttpResponse.BodyHandlers.ofString());
        }
        long deadline = System.nanoTime() + 10_000_000_000L;
        while (sagas() < 16 && System.nanoTime() < deadline) {
            Thread.sleep(5);
        }
        assertEquals(16, sagas());
        assertEquals(200, call("GET", "/health", null).statusCode());
        // No free place to wait: the order is accepted and the client polls GET /sagas/{id}.
        HttpResponse<String> r = call("POST", "/orders", poison("w-16", 30_000));
        assertEquals(202, r.statusCode(), r.body());
    }

    @Test
    void aNegativeWaitDoesNotWait() throws Exception {
        assertEquals(202, call("POST", "/orders", poison("n-1", -9_223_372_036_855L)).statusCode());
        assertEquals(202, call("POST", "/orders", poison("n-2", Long.MIN_VALUE)).statusCode());
    }

    /** With the old pattern this path kept a request thread busy for minutes; the client gives up after 10 s. */
    @Test
    void aPathFullOfSlashesIsAnsweredAtOnce() throws Exception {
        assertEquals(404, call("GET", "/orders" + "/".repeat(200_000) + "x", null).statusCode());
        assertEquals(200, call("GET", "/health///", null).statusCode(), "trailing slashes are still cut");
        assertEquals(404, call("GET", "/", null).statusCode());
    }

    /** Takes as long as the server gives a request to arrive (10 s); waits for the answer, not for a fixed time. */
    @Test
    void clientsThatNeverSendTheirBodyDoNotHoldEveryThreadForEver() throws Exception {
        List<Socket> stalled = new ArrayList<>();
        try {
            for (int i = 0; i < 16; i++) { // as many as the server has threads
                Socket s = new Socket("127.0.0.1", app.server().port());
                stalled.add(s);
                s.getOutputStream().write("POST /orders HTTP/1.1\r\nHost: x\r\nContent-Length: 50\r\n\r\n{"
                        .getBytes(StandardCharsets.US_ASCII));
            }
            HttpRequest health = HttpRequest.newBuilder(request("GET", "/health", null), (n, v) -> true)
                    .timeout(Duration.ofSeconds(60)).build();
            assertEquals(200, http.send(health, HttpResponse.BodyHandlers.ofString()).statusCode());
        } finally {
            for (Socket s : stalled) {
                s.close();
            }
        }
        assertEquals(0, sagas());
    }

    private static String poison(String orderId, long waitMs) {
        return "{\"orderId\":\"" + orderId + "\",\"sku\":\"sku-1\",\"amountMinor\":5,\"address\":\"nowhere\",\"waitMs\":"
                + waitMs + "}";
    }

    @Test
    void aRefusedFaultsRequestChangesNothing() throws Exception {
        assertEquals(400, call("POST", "/faults", "{\"drop\":0.5,\"duplicate\":7}").statusCode());
        Map<String, Object> now = Json.parseObject(call("POST", "/faults", "{}").body());
        assertEquals(0.0, ((Number) now.get("drop")).doubleValue());
        assertEquals(0.0, ((Number) now.get("duplicate")).doubleValue());
    }

    @Test
    void anUnexpectedExceptionAnswers500AndIsLogged() throws Exception {
        HttpResponse<String> r = call("POST", "/orders",
                "{\"orderId\":\"boom\",\"sku\":\"sku-1\",\"amountMinor\":100}");
        assertEquals(500, r.statusCode());
        assertEquals("internal error", Json.parseObject(r.body()).get("error"));
        String id = r.headers().firstValue("X-Request-Id").orElseThrow();
        assertTrue(logs.stream().anyMatch(l -> l.contains("\"requestId\":\"" + id + "\"")
                && l.contains("the log is broken")), String.join("\n", logs));
        assertFalse(r.body().contains("broken"), "no internals in the answer");
        assertEquals(200, call("GET", "/health", null).statusCode());
    }
}
