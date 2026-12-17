package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.saga.SagaApplication;
import com.tutorials.saga.http.Json;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

/**
 * The HTTP API on a free port, driven in real time.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class HttpApiTest {

    private SagaApplication.Running app;
    private String base;
    private final List<String> logs = new CopyOnWriteArrayList<>();
    private final HttpClient http = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY)
            .connectTimeout(Duration.ofSeconds(5)).build();

    @BeforeAll
    void start() throws Exception {
        app = SagaApplication.start(0, SagaApplication.demoConfig(), logs::add);
        base = "http://127.0.0.1:" + app.server().port();
    }

    @AfterAll
    void stop() {
        app.stop();
    }

    private HttpResponse<String> call(String method, String path, String body) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(15));
        b.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static Map<String, Object> json(HttpResponse<String> r) {
        return Json.parseObject(r.body());
    }

    @Test
    void healthAnswers() throws Exception {
        assertEquals(200, call("GET", "/health", null).statusCode());
    }

    @Test
    void postOrdersRunsASagaToTheEndAndGetSagasShowsIt() throws Exception {
        HttpResponse<String> r = call("POST", "/orders",
                "{\"orderId\":\"api-1\",\"sku\":\"sku-2\",\"qty\":2,\"amountMinor\":4200}");
        assertEquals(201, r.statusCode(), r.body());
        Map<String, Object> v = json(r);
        assertEquals("saga-api-1", v.get("sagaId"));
        assertEquals("COMPLETED", v.get("state"));
        assertEquals(true, v.get("consistent"));
        Map<String, Object> saga = json(call("GET", "/sagas/saga-api-1", null));
        assertEquals("COMPLETED", saga.get("state"));
        assertEquals(1L, ((Map<?, ?>) saga.get("effects")).get("charges"));
        assertTrue(((List<?>) saga.get("history")).size() >= 9);
        assertEquals("APPROVED", json(call("GET", "/orders/api-1", null)).get("status"));
    }

    @Test
    void aRetryWithTheSameBodyReplaysAndADifferentBodyIsRefused() throws Exception {
        String body = "{\"orderId\":\"api-2\",\"sku\":\"sku-3\",\"amountMinor\":1000}";
        assertEquals(201, call("POST", "/orders", body).statusCode());
        HttpResponse<String> again = call("POST", "/orders", body);
        assertEquals(200, again.statusCode());
        assertEquals("true", again.headers().firstValue("Idempotent-Replayed").orElse(""));
        HttpResponse<String> other = call("POST", "/orders",
                "{\"orderId\":\"api-2\",\"sku\":\"sku-3\",\"amountMinor\":9999}");
        assertEquals(422, other.statusCode());
    }

    @Test
    void aDeclinedCardIsCompensatedAndChoreographyWorksToo() throws Exception {
        Map<String, Object> v = json(call("POST", "/orders",
                "{\"orderId\":\"api-3\",\"sku\":\"sku-4\",\"amountMinor\":500,\"card\":\"tok_decline\","
                        + "\"mode\":\"choreography\"}"));
        assertEquals("COMPENSATED", v.get("state"));
        assertEquals("choreography", v.get("mode"));
        assertEquals("card declined", v.get("reason"));
    }

    @Test
    void cancellingAnEndedOrderIsAConflict() throws Exception {
        call("POST", "/orders", "{\"orderId\":\"api-4\",\"sku\":\"sku-5\",\"amountMinor\":700}");
        HttpResponse<String> r = call("POST", "/orders/api-4/cancel", "");
        assertEquals(409, r.statusCode());
        assertEquals("ALREADY_ENDED", json(r).get("result"));
    }

    @Test
    void anOrderThatDoesNotWaitIsAcceptedAndCanBeCancelledBeforePayment() throws Exception {
        HttpResponse<String> r = call("POST", "/orders",
                "{\"orderId\":\"api-5\",\"sku\":\"sku-6\",\"amountMinor\":700,\"wait\":false}");
        assertTrue(r.statusCode() == 202 || r.statusCode() == 201, r.body());
        HttpResponse<String> c = call("POST", "/orders/api-5/cancel", "");
        assertTrue(c.statusCode() == 202 || c.statusCode() == 409, c.body());
        long deadline = System.currentTimeMillis() + 5_000;
        Map<String, Object> saga = json(call("GET", "/sagas/saga-api-5", null));
        while (!List.of("COMPLETED", "COMPENSATED").contains(saga.get("state"))
                && System.currentTimeMillis() < deadline) {
            Thread.sleep(20);
            saga = json(call("GET", "/sagas/saga-api-5", null));
        }
        assertEquals(c.statusCode() == 202 ? "COMPENSATED" : "COMPLETED", saga.get("state"));
        assertEquals(true, saga.get("consistent"));
    }

    @Test
    void badRequestsGetClearErrors() throws Exception {
        assertEquals(400, call("POST", "/orders", "{\"sku\":\"sku-1\"}").statusCode());
        assertEquals(400, call("POST", "/orders", "not json").statusCode());
        assertEquals(404, call("GET", "/sagas/saga-nope", null).statusCode());
        assertEquals(404, call("GET", "/nope", null).statusCode());
        assertEquals(405, call("POST", "/metrics", "").statusCode());
    }

    @Test
    void instancesCanBeCrashedAndRestartedAndSagasStillEnd() throws Exception {
        assertEquals(200, call("POST", "/instances/orch-3/crash", "").statusCode());
        for (int i = 0; i < 10; i++) {
            HttpResponse<String> r = call("POST", "/orders",
                    "{\"orderId\":\"crash-" + i + "\",\"sku\":\"sku-7\",\"amountMinor\":100,\"waitMs\":10000}");
            assertTrue(r.statusCode() == 201, r.body());
        }
        assertEquals(200, call("POST", "/instances/orch-3/restart", "").statusCode());
        Map<String, Object> inst = json(call("GET", "/instances", null));
        assertTrue(inst.toString().contains("orch-3"), inst.toString());
        assertEquals(0L, json(call("GET", "/consistency", null)).get("inconsistent"));
    }

    @Test
    void metricsRequestIdsAndLogLines() throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create(base + "/orders"))
                .header("X-Request-Id", "trace-42")
                .POST(HttpRequest.BodyPublishers.ofString(
                        "{\"orderId\":\"api-6\",\"sku\":\"sku-8\",\"amountMinor\":100}"))
                .build();
        HttpResponse<String> r = http.send(req, HttpResponse.BodyHandlers.ofString());
        assertEquals("trace-42", r.headers().firstValue("X-Request-Id").orElse(""));
        // The access log line is written after the response has been sent.
        long deadline = System.currentTimeMillis() + 2_000;
        while (logs.stream().noneMatch(l -> l.contains("\"requestId\":\"trace-42\""))
                && System.currentTimeMillis() < deadline) {
            Thread.sleep(10);
        }
        assertTrue(logs.stream().anyMatch(l -> l.contains("\"requestId\":\"trace-42\"")
                && l.contains("\"sagaId\":\"saga-api-6\"")), String.join("\n", logs));
        assertTrue(logs.stream().anyMatch(l -> l.contains("\"msg\":\"saga ended\"")
                && l.contains("\"sagaId\":\"saga-api-6\"")));
        String scrape = call("GET", "/metrics", null).body();
        for (String name : List.of("saga_started_total", "saga_ended_total", "saga_in_flight", "saga_stuck",
                "saga_inconsistent 0", "bus_messages_total", "orchestrator_partitions_owned",
                "saga_duration_quantile_seconds", "saga_http_requests_total{route=\"POST /orders\"")) {
            assertTrue(scrape.contains(name), "missing " + name);
        }
    }
}
