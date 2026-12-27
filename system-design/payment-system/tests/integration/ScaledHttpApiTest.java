package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tutorials.payments.checkout.CheckoutSystem;
import com.tutorials.payments.http.PaymentHttpServer;
import com.tutorials.payments.metrics.Metrics;
import com.tutorials.payments.sharding.ShardedLedger;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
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
        assertEquals(0, after.get("clearingInFlight").get("USD").asLong());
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

    private String metrics() throws Exception {
        return call("GET", "/metrics", null).body();
    }

    private static long series(String metrics) {
        return metrics.lines().filter(l -> l.startsWith("payments_http_request_seconds_count{")).count();
    }

    @Test
    void threeHundredUnknownPathsAddOneMetricSeries() throws Exception {
        // Bug: every unknown path became a label of its own, each with a 512 KB histogram: a few
        // hundred 404s used up the memory of the server.
        metrics();
        long before = series(metrics());
        for (int i = 0; i < 300; i++) {
            assertEquals(404, call("GET", "/x" + i, null).status());
        }
        assertEquals(404, call("PURGE", "/payments", null).status());
        assertEquals(404, call("GET", "/payments/a/b/c", null).status());
        String after = metrics();
        assertEquals(before + 1, series(after));
        assertTrue(after.contains("payments_http_requests_total{route=\"other\",status=\"404\"} 302\n"), after);
        assertTrue(after.contains("route=\"GET /metrics\""));
    }

    @Test
    void aPathWithALongRunOfSlashesIsAnsweredAtOnce() throws Exception {
        // Bug: the pattern "/+$" took time that grows with the square of the run: 60,000 slashes kept
        // a request thread busy for half a minute, and eight such requests stopped the server.
        assertEquals(404, call("GET", "/x" + "/".repeat(150_000) + "y", null).status());
        assertEquals(200, call("GET", "/psps///", null).status());
    }

    @Test
    void aBodyOver64KilobytesIsRefusedWith413() throws Exception {
        String padded = checkout("o-1", "m_1", 2_000, "tok_visa");
        assertEquals(201, call("POST", "/checkouts", padded + " ".repeat(65_536 - padded.length())).status());
        Reply tooLong = call("POST", "/checkouts", padded + " ".repeat(65_537 - padded.length()));
        assertEquals(413, tooLong.status());
        assertEquals("the body is at most 65536 bytes", tooLong.json().get("error").asText());
    }

    /**
     * Eight clients announce a body and send none, so they hold all eight request threads. The
     * server closes them after 10 s, and the ninth client gets its answer.
     */
    @Test
    void clientsThatNeverSendTheirBodyDoNotBlockEverybodyElse() throws Exception {
        List<Socket> stalled = new ArrayList<>();
        try {
            for (int i = 0; i < 8; i++) {
                Socket s = new Socket("127.0.0.1", server.port());
                stalled.add(s);
                s.getOutputStream().write("POST /checkouts HTTP/1.1\r\nHost: x\r\nContent-Length: 10\r\n\r\n"
                        .getBytes(StandardCharsets.US_ASCII));
            }
            assertEquals(200, call("GET", "/psps", null).status());
            for (Socket s : stalled) {
                s.setSoTimeout(60_000);
                assertEquals(-1, s.getInputStream().read(), "closed by the server");
            }
        } finally {
            for (Socket s : stalled) {
                s.close();
            }
        }
    }

    @Test
    void anOrderIsCheckedBeforeAnythingIsCharged() throws Exception {
        assertEquals(201, call("POST", "/checkouts", checkout("o-1", "m_1", 2_000, "tok_visa")).status());
        assertEquals(422, call("POST", "/checkouts", checkout("o-1", "m_2", 2_000, "tok_visa")).status());
        assertEquals(422, call("POST", "/checkouts", checkout("o-1", "m_1", 9_000, "tok_visa")).status());
        assertEquals(400, call("POST", "/checkouts", checkout("o-2", "m_1", 20, "tok_visa")).status());
        assertEquals(400, call("POST", "/checkouts", checkout("o-2", "m_1", Long.MAX_VALUE, "tok_visa")).status());
        assertEquals(400, call("POST", "/checkouts", checkout("o-2", "m_1", 2_000, "tok_visa")
                .replace("USD", "dollars?")).status());
        // An id with a slash could be charged, but GET /checkouts/{id} and .../approve would never find it.
        assertEquals(400, call("POST", "/checkouts", checkout("o/2", "m_1", 200_000, "tok_visa")).status());
        Reply dots = call("POST", "/checkouts", checkout("..", "m_1", 200_000, "tok_visa")); // a path to elsewhere
        assertEquals("orderId must be 1 to 128 letters, digits, '.', '_', ':' or '-', the first a letter or a digit",
                dots.json().get("error").asText());
        assertEquals(404, call("GET", "/checkouts/o-2", null).status());
    }

    @Test
    void anExpiryAgeOutsideAYearIsRefused() throws Exception {
        for (String age : List.of("-5", "31536001", "9223372036854775807", "\"5\"")) {
            assertEquals(400, call("POST", "/checkouts/expire", "{\"maxAgeSeconds\":" + age + "}").status(), age);
        }
        assertEquals("{\"cancelled\":0}", call("POST", "/checkouts/expire", "{\"maxAgeSeconds\":0}").body());
    }

    @Test
    void moneyInFlightIsReportedPerCurrency() throws Exception {
        String from = system.ledger().merchantAccount("m_1", "EUR");
        String to = null;
        for (int i = 2; to == null; i++) {
            String a = system.ledger().merchantAccount("m_" + i, "EUR");
            to = system.ledger().shardOf(a) == system.ledger().shardOf(from) ? null : a;
        }
        String target = to;
        system.ledger().crashBetweenLegs(id -> true);
        assertThrows(ShardedLedger.SimulatedCrash.class,
                () -> system.ledger().move("mv-1", from, target, 700, "EUR"));
        String text = metrics();
        assertTrue(text.contains("ledger_clearing_in_flight_minor{currency=\"EUR\"} 700\n"), text);
        assertTrue(text.contains("ledger_clearing_in_flight_minor{currency=\"USD\"} 0\n"), text);
        JsonNode shards = call("GET", "/ledger/shards", null).json();
        assertEquals(700, shards.get("clearingInFlight").get("EUR").asLong());
    }
}
