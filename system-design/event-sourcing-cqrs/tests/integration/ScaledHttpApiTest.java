package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tutorials.eventsourcing.ScaledBankApplication;
import com.tutorials.eventsourcing.http.BankHttpServer;
import com.tutorials.eventsourcing.support.ManualClock;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The scaled application over real HTTP: partitioned store, pull-based projection,
 * read-your-writes, metrics and structured request logs. The projection worker is NOT
 * started, so the test decides when the read model catches up.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class ScaledHttpApiTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final HttpClient client = HttpClient.newBuilder()
            .proxy(HttpClient.Builder.NO_PROXY)
            .connectTimeout(Duration.ofSeconds(5))
            .build();
    private final List<String> logs = new CopyOnWriteArrayList<>();
    private ScaledBankApplication app;
    private BankHttpServer server;
    private String base;

    @BeforeEach
    void start() throws Exception {
        app = ScaledBankApplication.create(new ManualClock(Instant.parse("2026-06-01T00:00:00Z")), 10, 4);
        server = app.httpServer(0, logs::add);
        server.start();
        base = "http://127.0.0.1:" + server.port();
    }

    @AfterEach
    void stop() {
        server.stop();
        app.close();
    }

    private HttpResponse<String> send(String method, String path, String body, String requestId) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path))
                .timeout(Duration.ofSeconds(15))
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(body))
                .header("Content-Type", "application/json");
        if (requestId != null) {
            b.header("X-Request-Id", requestId);
        }
        return client.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String path, String body) throws Exception {
        return send("POST", path, body, null);
    }

    private HttpResponse<String> get(String path) throws Exception {
        return send("GET", path, null, null);
    }

    private static JsonNode json(HttpResponse<String> r) throws Exception {
        return JSON.readTree(r.body());
    }

    @Test
    void aPlainReadIsStaleButAMinPositionReadIsNot() throws Exception {
        post("/accounts", "{\"accountId\":\"ada\",\"owner\":\"Ada\"}");
        app.pumpProjection(100);
        HttpResponse<String> deposit = post("/accounts/ada/deposits", "{\"amountCents\":500}");
        assertEquals(200, deposit.statusCode());
        long position = json(deposit).get("position").asLong();
        assertEquals(2, position);
        assertEquals("2", deposit.headers().firstValue("X-Position").orElseThrow());

        HttpResponse<String> stale = get("/accounts/ada");
        assertEquals(200, stale.statusCode());
        assertEquals(0, json(stale).get("balanceCents").asLong(), "eventual consistency: the deposit is not visible");
        assertEquals("1", stale.headers().firstValue("X-Projection-Position").orElseThrow());

        HttpResponse<String> timedOut = get("/accounts/ada?minPosition=" + position + "&timeoutMs=50");
        assertEquals(504, timedOut.statusCode());
        assertEquals(1, json(timedOut).get("projectionPosition").asLong());

        app.pumpProjection(100);
        HttpResponse<String> fresh = get("/accounts/ada?minPosition=" + position);
        assertEquals(200, fresh.statusCode());
        assertEquals(500, json(fresh).get("balanceCents").asLong());
    }

    @Test
    void aWaitingReadReturnsAsSoonAsTheProjectionCatchesUp() throws Exception {
        post("/accounts", "{\"accountId\":\"bob\",\"owner\":\"Bob\"}");
        long position = json(post("/accounts/bob/deposits", "{\"amountCents\":70}")).get("position").asLong();
        CompletableFuture<HttpResponse<String>> waiting = CompletableFuture.supplyAsync(() -> {
            try {
                return get("/accounts/bob?minPosition=" + position + "&timeoutMs=10000");
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        Thread.sleep(50);
        assertTrue(!waiting.isDone(), "still waiting for the projection");
        app.pumpProjection(100);
        HttpResponse<String> answer = waiting.get(10, TimeUnit.SECONDS);
        assertEquals(200, answer.statusCode());
        assertEquals(70, json(answer).get("balanceCents").asLong());
        assertEquals(400, get("/accounts/bob?minPosition=abc").statusCode());
    }

    @Test
    void metricsCountCommandsEventsConflictsAndLag() throws Exception {
        post("/accounts", "{\"accountId\":\"ada\",\"owner\":\"Ada\"}");
        post("/accounts/ada/deposits", "{\"amountCents\":100}");
        post("/accounts/ada/deposits", "{\"amountCents\":100}");
        assertEquals(422, post("/accounts/ada/withdrawals", "{\"amountCents\":999}").statusCode());
        HttpRequest stale = HttpRequest.newBuilder(URI.create(base + "/accounts/ada/deposits"))
                .header("If-Match", "\"1\"").POST(HttpRequest.BodyPublishers.ofString("{\"amountCents\":1}")).build();
        assertEquals(409, client.send(stale, HttpResponse.BodyHandlers.ofString()).statusCode());

        String metrics = get("/metrics").body();
        assertTrue(metrics.contains("es_commands_total{type=\"deposit\",result=\"ok\"} 2"), metrics);
        assertTrue(metrics.contains("es_commands_total{type=\"withdraw\",result=\"rejected\"} 1"), metrics);
        assertTrue(metrics.contains("es_commands_total{type=\"deposit\",result=\"conflict\"} 1"), metrics);
        assertTrue(metrics.contains("es_command_conflicts_total{outcome=\"returned\"} 1"), metrics);
        assertTrue(metrics.contains("es_events_appended_total 3"), metrics);
        assertTrue(metrics.contains("es_projection_lag_events 3"), metrics);
        assertTrue(metrics.contains("es_store_head_position 3"), metrics);
        assertTrue(metrics.contains("es_command_latency_seconds_count{type=\"deposit\"} 3"), metrics);
        assertTrue(metrics.contains("es_partition_events{partition=\""), metrics);

        app.pumpProjection(100);
        assertTrue(get("/metrics").body().contains("es_projection_lag_events 0"));
    }

    @Test
    void everyRequestIsLoggedAsOneJsonLineWithItsRequestId() throws Exception {
        HttpResponse<String> r = send("POST", "/accounts", "{\"accountId\":\"ada\",\"owner\":\"Ada\"}", "trace-42");
        assertEquals("trace-42", r.headers().firstValue("X-Request-Id").orElseThrow());
        HttpResponse<String> generated = send("GET", "/accounts/nobody", null, "bad id with spaces");
        String id = generated.headers().firstValue("X-Request-Id").orElseThrow();
        assertTrue(id.matches("req-\\d{6}"), id);

        JsonNode first = JSON.readTree(logs.get(0));
        assertEquals("trace-42", first.get("requestId").asText());
        assertEquals("open", first.get("op").asText());
        assertEquals(201, first.get("status").asInt());
        assertEquals("INFO", first.get("level").asText());
        JsonNode second = JSON.readTree(logs.get(1));
        assertEquals(id, second.get("requestId").asText());
        assertEquals(404, second.get("status").asInt());
        assertEquals("WARN", second.get("level").asText());
    }

    @Test
    void aRebuildSwitchesTheServedReadModel() throws Exception {
        post("/accounts", "{\"accountId\":\"ada\",\"owner\":\"Ada\"}");
        for (int i = 0; i < 20; i++) {
            post("/accounts/ada/deposits", "{\"amountCents\":10}");
        }
        app.pumpProjection(1_000);
        var result = app.rebuildReadModel(5);
        assertEquals(21, result.finalPosition());
        assertEquals(200, json(get("/accounts/ada")).get("balanceCents").asLong());
        assertTrue(get("/metrics").body().contains("es_read_model_generation 2"));
    }
}
