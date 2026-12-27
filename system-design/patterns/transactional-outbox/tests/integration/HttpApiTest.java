package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tutorials.outbox.OutboxService;
import com.tutorials.outbox.http.OutboxHttpServer;
import com.tutorials.outbox.metrics.Metrics;
import com.tutorials.outbox.support.VirtualClock;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The order and outbox endpoints over real HTTP (com.sun.net.httpserver on 127.0.0.1,
 * port 0). Background work runs only when the test calls {@code POST /admin/pump}, and
 * time is a virtual clock, so every assertion is deterministic.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class HttpApiTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final HttpClient client = HttpClient.newBuilder()
            .proxy(HttpClient.Builder.NO_PROXY)
            .connectTimeout(Duration.ofSeconds(5))
            .build();
    private final VirtualClock clock = new VirtualClock(1_000_000);
    private OutboxHttpServer server;
    private String base;

    /** Response status, headers and parsed body. */
    private record Reply(int status, JsonNode body, String text, HttpResponse<String> raw) {
    }

    private void start(OutboxService.Settings settings) throws Exception {
        Metrics metrics = new Metrics();
        OutboxService service = new OutboxService(settings, clock, metrics, line -> { });
        server = new OutboxHttpServer(0, service, metrics, line -> { });
        server.start();
        base = "http://127.0.0.1:" + server.port();
    }

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop();
        }
    }

    private Reply send(String method, String path, String body) throws Exception {
        return send(method, path, body, null);
    }

    private Reply send(String method, String path, String body, String requestId) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path))
                .timeout(Duration.ofSeconds(10))
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(body))
                .header("Content-Type", "application/json");
        if (requestId != null) {
            b.header("X-Request-Id", requestId);
        }
        HttpResponse<String> response = client.send(b.build(), HttpResponse.BodyHandlers.ofString());
        JsonNode json = null;
        if (response.body().startsWith("{")) {
            json = JSON.readTree(response.body());
        }
        return new Reply(response.statusCode(), json, response.body(), response);
    }

    private static String order(String id, long cents) {
        return "{\"orderId\":\"" + id + "\",\"customerId\":\"c-1\",\"amountCents\":" + cents + "}";
    }

    private void pump(int rounds) throws Exception {
        for (int i = 0; i < rounds; i++) {
            assertEquals(200, send("POST", "/admin/pump", null).status());
            clock.advance(100);
        }
    }

    @Test
    void createIsIdempotentAndWritesTheEventInTheSameTransaction() throws Exception {
        start(OutboxService.Settings.defaults());
        Reply created = send("POST", "/orders", order("o-1", 1250));
        assertEquals(201, created.status());
        assertEquals("NEW", created.body().get("status").asText());
        assertEquals("OrderCreated", created.body().get("eventType").asText());
        JsonNode stats = send("GET", "/outbox/stats", null).body();
        assertEquals(1, stats.get("outbox").get("pending").asLong(), "the row is there before any relay ran");

        Reply replay = send("POST", "/orders", order("o-1", 1250));
        assertEquals(200, replay.status());
        assertTrue(replay.body().get("replayed").asBoolean());
        assertEquals(409, send("POST", "/orders", order("o-1", 999)).status(), "same id, other body");
        assertEquals(1, send("GET", "/outbox/stats", null).body().get("outbox").get("pending").asLong(),
                "a replay writes no second event");
    }

    @Test
    void relaysPublishAndTheInboxConsumerAppliesOnce() throws Exception {
        start(OutboxService.Settings.defaults());
        for (int i = 1; i <= 10; i++) {
            assertEquals(201, send("POST", "/orders", order("o-" + i, 100 * i)).status());
        }
        assertEquals(200, send("POST", "/orders/o-3/status", "{\"status\":\"PAID\"}").status());
        assertEquals(409, send("POST", "/orders/o-3/status", "{\"status\":\"NEW\"}").status(), "PAID cannot go back");
        pump(3);
        JsonNode stats = send("GET", "/outbox/stats", null).body();
        assertEquals(0, stats.get("outbox").get("pending").asLong());
        assertEquals(11, stats.get("broker").get("distinctEvents").asLong());
        assertEquals(11, stats.get("consumer").get("applied").asLong());
        assertEquals(0, stats.get("consumer").get("duplicateApplies").asLong());
        assertEquals(3, stats.get("relays").size());
        assertEquals("PAID", send("GET", "/orders/o-3", null).body().get("status").asText());
    }

    @Test
    void badInputIsRefusedWithAClearStatus() throws Exception {
        start(OutboxService.Settings.defaults());
        assertEquals(400, send("POST", "/orders", "{\"orderId\":\"o-1\"}").status());
        assertEquals(400, send("POST", "/orders", "{\"orderId\":\"o-1\",\"customerId\":\"c\",\"amountCents\":1.5}")
                .status());
        assertEquals(400, send("POST", "/orders", "not json").status());
        assertEquals(404, send("GET", "/orders/nope", null).status());
        assertEquals(404, send("GET", "/nothing-here", null).status());
        assertEquals(404, send("POST", "/admin/relays/relay-99/crash", null).status());
    }

    @Test
    void backPressureRefusesWritesWithRetryAfter() throws Exception {
        start(OutboxService.Settings.defaults().withBackPressure(3, 1));
        assertEquals(200, send("POST", "/admin/broker", "{\"down\":true}").status());
        int created = 0;
        Reply refused = null;
        for (int i = 1; i <= 10 && refused == null; i++) {
            Reply r = send("POST", "/orders", order("o-" + i, 100));
            if (r.status() == 201) {
                created++;
            } else {
                refused = r;
            }
        }
        assertEquals(3, created);
        assertEquals(503, refused.status());
        assertEquals("1", refused.raw().headers().firstValue("Retry-After").orElse(""));
        pump(2);
        assertEquals(3, send("GET", "/outbox/stats", null).body().get("outbox").get("pending").asLong(),
                "broker down: the backlog waits in the outbox");

        assertEquals(200, send("POST", "/admin/broker", "{\"down\":false}").status());
        clock.advance(10_000); // past every partition's back-off
        pump(3);
        JsonNode stats = send("GET", "/outbox/stats", null).body();
        assertEquals(0, stats.get("outbox").get("pending").asLong());
        assertEquals(3, stats.get("consumer").get("applied").asLong());
        assertEquals(201, send("POST", "/orders", order("o-after", 100)).status(), "accepted again");
    }

    @Test
    void metricsAndRequestIdsAreExposed() throws Exception {
        start(OutboxService.Settings.defaults());
        Reply r = send("POST", "/orders", order("o-1", 100), "trace-abc");
        assertEquals("trace-abc", r.raw().headers().firstValue("X-Request-Id").orElse(""));
        assertTrue(send("GET", "/health", null).raw().headers().firstValue("X-Request-Id").orElse("")
                .startsWith("req-"));
        pump(2);
        String text = send("GET", "/metrics", null).text();
        assertTrue(text.contains("outbox_events_published_total 1\n"), text);
        assertTrue(text.contains("outbox_orders_total{result=\"created\"} 1\n"));
        assertTrue(text.contains("outbox_publish_lag_seconds_count 1\n"));
        assertTrue(text.contains("outbox_oldest_pending_age_seconds 0"));
        assertTrue(text.contains("outbox_consumer_duplicate_applies 0\n"));
        assertTrue(text.contains("outbox_request_latency_seconds_count{op=\"write\"} 1\n"));
    }

    @Test
    void anOrderIdThatCannotBeReadBackIsRefused() throws Exception {
        start(OutboxService.Settings.defaults());
        for (String id : List.of("a/b", "..", "a b", "a?b", "-a")) {
            assertEquals(400, send("POST", "/orders", order(id, 100)).status(), id);
        }
        assertEquals(201, send("POST", "/orders", order("2026_o-1.b", 100)).status());
        assertEquals(200, send("GET", "/orders/2026_o-1.b", null).status());
        assertEquals(400, send("POST", "/orders/2026_o-1.b/status", "{}").status());
    }

    /** With the old pattern this path kept a request thread busy for minutes; the client gives up after 10 s. */
    @Test
    void aPathFullOfSlashesIsAnsweredAtOnce() throws Exception {
        start(OutboxService.Settings.defaults());
        assertEquals(404, send("GET", "/orders" + "/".repeat(200_000) + "x", null).status());
        assertEquals(200, send("GET", "/health///", null).status(), "trailing slashes are still cut");
        assertEquals(404, send("GET", "/", null).status());
    }

    /** Takes as long as the server gives a request to arrive (10 s); waits for the answer, not for a fixed time. */
    @Test
    void clientsThatNeverSendTheirBodyDoNotHoldEveryThreadForEver() throws Exception {
        start(OutboxService.Settings.defaults());
        List<Socket> stalled = new ArrayList<>();
        try {
            for (int i = 0; i < 8; i++) { // as many as the server has threads
                Socket s = new Socket("127.0.0.1", server.port());
                stalled.add(s);
                s.getOutputStream().write("POST /orders HTTP/1.1\r\nHost: x\r\nContent-Length: 50\r\n\r\n{"
                        .getBytes(StandardCharsets.US_ASCII));
            }
            HttpRequest health = HttpRequest.newBuilder(URI.create(base + "/health"))
                    .timeout(Duration.ofSeconds(60)).build();
            assertEquals(200, client.send(health, HttpResponse.BodyHandlers.ofString()).statusCode());
        } finally {
            for (Socket s : stalled) {
                s.close();
            }
        }
    }
}
