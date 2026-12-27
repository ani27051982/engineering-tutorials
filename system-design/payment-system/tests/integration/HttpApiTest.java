package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tutorials.payments.http.PaymentHttpServer;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The payment API over real HTTP (com.sun.net.httpserver on 127.0.0.1).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class HttpApiTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String PAYMENT =
            "{\"merchantId\":\"m_coffee\",\"amountMinor\":2000,\"currency\":\"USD\",\"cardToken\":\"tok_visa\"}";

    private final HttpClient client = HttpClient.newBuilder()
            .proxy(HttpClient.Builder.NO_PROXY)
            .connectTimeout(Duration.ofSeconds(30))
            .build();
    private final World world = new World();
    private PaymentHttpServer server;
    private String base;

    private record Reply(int status, JsonNode body, Optional<String> replayed) {
    }

    @BeforeEach
    void start() throws Exception {
        server = new PaymentHttpServer(0, world.service, world.psp, world.clock);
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
        return new Reply(r.statusCode(), JSON.readTree(r.body()), r.headers().firstValue("Idempotent-Replayed"));
    }

    @Test
    void createReplayAndRejectReusedOrMissingKeys() throws Exception {
        Reply first = call("POST", "/payments", PAYMENT, "Idempotency-Key", "order-1");
        assertEquals(201, first.status());
        assertEquals("SUCCEEDED", first.body().get("status").asText());
        assertTrue(first.replayed().isEmpty());
        Reply again = call("POST", "/payments", PAYMENT, "Idempotency-Key", "order-1");
        assertEquals(201, again.status());
        assertEquals(Optional.of("true"), again.replayed());
        assertEquals(first.body(), again.body());
        assertEquals(422, call("POST", "/payments", PAYMENT.replace("2000", "2500"), "Idempotency-Key", "order-1")
                .status());
        assertEquals(400, call("POST", "/payments", PAYMENT).status());
        assertEquals(400, call("POST", "/payments", PAYMENT.replace("2000", "20.00"), "Idempotency-Key", "x")
                .status());
        assertEquals(1, world.psp.calls());
        assertEquals("pay_1", call("GET", "/payments/pay_1", null).body().get("id").asText());
        assertEquals(404, call("GET", "/payments/pay_9", null).status());
    }

    @Test
    void refundsAndTheLedgerOverHttp() throws Exception {
        call("POST", "/payments", PAYMENT, "Idempotency-Key", "order-1");
        Reply refund = call("POST", "/payments/pay_1/refunds", "{\"amountMinor\":500}", "Idempotency-Key", "r1");
        assertEquals(201, refund.status());
        assertEquals("PARTIALLY_REFUNDED", refund.body().get("status").asText());
        assertEquals(400, call("POST", "/payments/pay_1/refunds", "{\"amountMinor\":1501}", "Idempotency-Key", "r2")
                .status());
        JsonNode accounts = call("GET", "/ledger/accounts", null).body();
        assertTrue(accounts.get("balanced").asBoolean());
        assertEquals(1500, accounts.get("balances").get("psp_receivable:USD").asLong());
        JsonNode txs = call("GET", "/ledger/transactions?reference=pay_1", null).body().get("transactions");
        assertEquals(2, txs.size());
        assertEquals("REFUND", txs.get(1).get("kind").asText());
    }

    @Test
    void anUnknownPaymentResolvedByAWebhookAndATamperedOneRejected() throws Exception {
        call("POST", "/fake-psp/script", "{\"behaviors\":[\"TIMEOUT_AFTER_PROCESSING\","
                + "\"TIMEOUT_AFTER_PROCESSING\",\"TIMEOUT_AFTER_PROCESSING\"]}");
        assertEquals("UNKNOWN", call("POST", "/payments", PAYMENT, "Idempotency-Key", "o").body().get("status")
                .asText());
        JsonNode hook = call("POST", "/fake-psp/webhooks", "{\"eventId\":\"evt_1\",\"chargeId\":\"ch_1\"}").body();
        String payload = hook.get("payload").asText();
        String signature = hook.get("signature").asText();
        Reply bad = call("POST", "/webhooks/psp", payload.replace("2000", "9999"), "Psp-Signature", signature);
        assertEquals(400, bad.status());
        assertEquals("NO_VALID_SIGNATURE", bad.body().get("reason").asText());
        Reply ok = call("POST", "/webhooks/psp", payload, "Psp-Signature", signature);
        assertEquals(200, ok.status());
        assertEquals("APPLIED", ok.body().get("outcome").asText());
        assertEquals("SUCCEEDED", call("GET", "/payments/pay_1", null).body().get("status").asText());
    }

    @Test
    void resolveAndReconcileOverHttp() throws Exception {
        call("POST", "/fake-psp/script", "{\"behaviors\":[\"TIMEOUT_BEFORE_PROCESSING\","
                + "\"TIMEOUT_BEFORE_PROCESSING\",\"TIMEOUT_BEFORE_PROCESSING\"]}");
        call("POST", "/payments", PAYMENT, "Idempotency-Key", "o1");
        assertEquals("FAILED", call("POST", "/payments/pay_1/resolve", null).body().get("status").asText());
        assertEquals(409, call("POST", "/payments/pay_1/refunds", "{\"amountMinor\":1}", "Idempotency-Key", "r")
                .status());
        call("POST", "/payments", PAYMENT, "Idempotency-Key", "o2");
        JsonNode report = call("POST", "/reconciliation", null).body();
        assertTrue(report.get("clean").asBoolean());
        assertEquals("ch_1", report.get("matched").get(0).asText());
        assertEquals(404, call("GET", "/nowhere", null).status());
        assertEquals(400, call("POST", "/reconciliation", "{\"cutoff\":12345}").status(), "never read as \"now\"");
        assertEquals(400, call("POST", "/reconciliation", "{\"cutoff\":\"yesterday\"}").status());
    }
}
