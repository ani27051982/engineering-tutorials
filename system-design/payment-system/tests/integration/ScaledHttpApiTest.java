package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tutorials.payments.checkout.CheckoutSystem;
import com.tutorials.payments.http.PaymentHttpServer;
import com.tutorials.payments.metrics.Metrics;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The scale layer over real HTTP on a free port: the checkout saga, routed providers,
 * the sharded ledger, request ids, JSON logs and GET /metrics.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class ScaledHttpApiTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final HttpClient client = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY)
            .connectTimeout(Duration.ofSeconds(30)).build();
    private final World world = new World();
    private final CheckoutSystem system = CheckoutSystem.demo(world.clock);
    private final List<String> logs = new CopyOnWriteArrayList<>();
    private PaymentHttpServer server;
    private String base;

    private record Reply(int status, String body, HttpResponse<String> raw) {
        JsonNode json() throws Exception {
            return JSON.readTree(body);
        }
    }

    @BeforeEach
    void start() throws Exception {
        server = new PaymentHttpServer(0, world.service, world.psp, world.clock, system, new Metrics(), logs::add);
        server.start();
        base = "http://127.0.0.1:" + server.port();
    }

    @AfterEach
    void stop() {
        server.stop();
    }

    private Reply call(String method, String path, String body, String... headers) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(60))
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(body));
        for (int i = 0; i < headers.length; i += 2) {
            b.header(headers[i], headers[i + 1]);
        }
        HttpResponse<String> r = client.send(b.build(), HttpResponse.BodyHandlers.ofString());
        return new Reply(r.statusCode(), r.body(), r);
    }

    private static String checkout(String orderId, String merchant, long amount, String token) {
        return "{\"orderId\":\"" + orderId + "\",\"merchantId\":\"" + merchant + "\",\"amountMinor\":" + amount
                + ",\"currency\":\"USD\",\"cardToken\":\"" + token + "\"}";
    }

    @Test
    void aCheckoutRunsTheWholeSagaAndARetryReturnsTheSameOrder() throws Exception {
        Reply first = call("POST", "/checkouts", checkout("o-1", "m_hot", 2_000, "tok_visa"));
        assertEquals(201, first.status());
        assertEquals("CONFIRMED", first.json().get("status").asText());
        assertEquals("psp_a", first.json().get("payment").get("psp").asText());
        assertEquals(1, first.json().get("notifications").size());
        Reply again = call("POST", "/checkouts", checkout("o-1", "m_hot", 2_000, "tok_visa"));
        assertEquals(first.json().get("payment"), again.json().get("payment"));
        assertEquals(1, again.json().get("notifications").size());
        assertEquals(first.json(), call("GET", "/checkouts/o-1", null).json());
        assertEquals(404, call("GET", "/checkouts/o-404", null).status());
    }

    @Test
    void reviewAndApproveAndALostAnswerResolvedByTheStatusQuery() throws Exception {
        Reply held = call("POST", "/checkouts", checkout("o-big", "m_1", 200_000, "tok_visa"));
        assertEquals("IN_REVIEW", held.json().get("status").asText());
        assertEquals("CONFIRMED", call("POST", "/checkouts/o-big/approve", "").json().get("status").asText());
        assertEquals(200, call("POST", "/psps/psp_a/script", "{\"outcomes\":[\"SLOW\"]}").status());
        Reply slow = call("POST", "/checkouts", checkout("o-slow", "m_1", 1_500, "tok_visa"));
        assertEquals("CONFIRMED", slow.json().get("status").asText());
        assertTrue(slow.json().get("payment").get("trail").toString().contains("status query found succeeded"));
        assertEquals(400, call("POST", "/psps/psp_a/script", "{\"outcomes\":[\"MAYBE\"]}").status());
        JsonNode psps = call("GET", "/psps", null).json();
        assertEquals("psp_a", psps.get("psps").get(0).get("name").asText());
    }

    @Test
    void theShardedLedgerBalancesAfterARollUp() throws Exception {
        for (int i = 0; i < 20; i++) {
            call("POST", "/checkouts", checkout("o-" + i, i % 2 == 0 ? "m_hot" : "m_" + i, 1_000 + i, "tok_visa"));
        }
        JsonNode before = call("GET", "/ledger/shards", null).json();
        assertEquals(0, before.get("imbalance").asLong());
        assertEquals(4, before.get("shards").size());
        assertTrue(call("POST", "/ledger/rollup", "").json().get("movedMinor").asLong() > 0);
        JsonNode after = call("GET", "/ledger/shards", null).json();
        assertEquals(0, after.get("imbalance").asLong());
        assertEquals(0, after.get("clearingInFlight").asLong());
    }

    @Test
    void metricsRequestIdsAndJsonLogs() throws Exception {
        Reply r = call("POST", "/checkouts", checkout("o-1", "m_1", 2_000, "tok_visa"), "X-Request-Id", "trace-42");
        assertEquals("trace-42", r.raw().headers().firstValue("X-Request-Id").orElseThrow());
        Reply generated = call("GET", "/checkouts/o-1", null, "X-Request-Id", "bad id with spaces");
        assertTrue(generated.raw().headers().firstValue("X-Request-Id").orElseThrow().startsWith("req-"));
        Reply m = call("GET", "/metrics", null);
        assertEquals(200, m.status());
        assertTrue(m.raw().headers().firstValue("Content-Type").orElseThrow().startsWith("text/plain; version=0.0.4"));
        String text = m.body();
        assertTrue(text.contains("payments_http_requests_total{route=\"POST /checkouts\",status=\"201\"} 1\n"), text);
        assertTrue(text.contains("payments_http_requests_total{route=\"GET /checkouts/{id}\",status=\"200\"} 1\n"));
        assertTrue(text.contains("checkout_orders{status=\"CONFIRMED\"} 1\n"));
        assertTrue(text.contains("ledger_imbalance_minor 0\n"));
        assertTrue(text.contains("psp_circuit_state{psp=\"psp_a\"} 0\n"));
        JsonNode line = JSON.readTree(logs.get(0));
        assertEquals("trace-42", line.get("requestId").asText());
        assertEquals("POST /checkouts", line.get("route").asText());
        assertEquals(201, line.get("status").asInt());
    }
}
