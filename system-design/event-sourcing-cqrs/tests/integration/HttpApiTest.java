package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tutorials.eventsourcing.BankApplication;
import com.tutorials.eventsourcing.http.BankHttpServer;
import com.tutorials.eventsourcing.support.ManualClock;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Command and query endpoints over real HTTP (com.sun.net.httpserver on
 * localhost).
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
    private BankHttpServer server;
    private String base;

    /** Response status, body and ETag. */
    private record Reply(int status, JsonNode body, String etag) {
    }

    @BeforeEach
    void start() throws Exception {
        BankApplication app = BankApplication.create(new ManualClock(Instant.parse("2026-06-01T00:00:00Z")), 3);
        server = app.httpServer(0);
        server.start();
        base = "http://127.0.0.1:" + server.port();
    }

    @AfterEach
    void stop() {
        server.stop();
    }

    private Reply send(String method, String path, String body, String ifMatch) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(base + path))
                .timeout(Duration.ofSeconds(10))
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(body))
                .header("Content-Type", "application/json");
        if (ifMatch != null) {
            builder.header("If-Match", ifMatch);
        }
        HttpResponse<String> response = client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        return new Reply(response.statusCode(), JSON.readTree(response.body()),
                response.headers().firstValue("ETag").orElse(null));
    }

    private Reply post(String path, String body) throws Exception {
        return send("POST", path, body, null);
    }

    private Reply get(String path) throws Exception {
        return send("GET", path, null, null);
    }

    @Test
    void commandsChangeStateAndQueriesReadTheProjection() throws Exception {
        Reply opened = post("/accounts", "{\"accountId\":\"acc-1\",\"owner\":\"Ada\"}");
        assertEquals(201, opened.status());
        assertEquals("\"1\"", opened.etag());
        assertEquals(200, post("/accounts/acc-1/deposits", "{\"amountCents\":5000}").status());
        Reply withdrew = post("/accounts/acc-1/withdrawals", "{\"amountCents\":1500}");
        assertEquals(3, withdrew.body().get("version").asLong());
        assertEquals("MoneyWithdrawn", withdrew.body().get("events").get(0).asText());

        Reply summary = get("/accounts/acc-1");
        assertEquals(200, summary.status());
        assertEquals(3_500, summary.body().get("balanceCents").asLong());
        assertEquals(2, summary.body().get("transactionCount").asInt());
        assertEquals("\"3\"", summary.etag());

        Reply events = get("/accounts/acc-1/events");
        assertEquals(3, events.body().size());
        assertEquals("AccountOpened", events.body().get(0).get("type").asText());
        assertEquals(1_500, events.body().get(2).get("amountCents").asLong());

        post("/accounts", "{\"accountId\":\"acc-2\",\"owner\":\"Bob\"}");
        assertEquals(2, get("/accounts").body().size());
    }

    @Test
    void ifMatchGivesClientsOptimisticConcurrency() throws Exception {
        post("/accounts", "{\"accountId\":\"acc\",\"owner\":\"Ada\"}");
        assertEquals(200, send("POST", "/accounts/acc/deposits", "{\"amountCents\":100}", "\"1\"").status());
        // A second client that also read version 1 now loses.
        Reply stale = send("POST", "/accounts/acc/deposits", "{\"amountCents\":100}", "\"1\"");
        assertEquals(409, stale.status());
        assertEquals(2, stale.body().get("currentVersion").asLong());
        assertEquals(400, send("POST", "/accounts/acc/deposits", "{\"amountCents\":1}", "abc").status());
    }

    @Test
    void errorsMapToStatusCodes() throws Exception {
        post("/accounts", "{\"accountId\":\"acc\",\"owner\":\"Ada\"}");
        assertEquals(409, post("/accounts", "{\"accountId\":\"acc\",\"owner\":\"Eve\"}").status());
        assertEquals(422, post("/accounts/acc/withdrawals", "{\"amountCents\":1}").status());
        assertEquals(404, post("/accounts/ghost/deposits", "{\"amountCents\":1}").status());
        assertEquals(400, post("/accounts/acc/deposits", "{\"amountCents\":0}").status());
        assertEquals(400, post("/accounts/acc/deposits", "{\"amountCents\":1.5}").status());
        assertEquals(400, post("/accounts", "{\"owner\":\"Ada\"}").status());
        assertEquals(404, get("/accounts/ghost").status());
        assertEquals(404, get("/accounts/ghost/events").status());
        assertEquals(404, get("/accounts/acc/unknown").status());
        Reply error = post("/accounts/acc/withdrawals", "{\"amountCents\":1}");
        assertTrue(error.body().get("error").asText().contains("balance"));
    }
}
