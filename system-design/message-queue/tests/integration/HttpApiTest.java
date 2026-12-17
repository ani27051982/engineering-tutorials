package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tutorials.messagequeue.Broker;
import com.tutorials.messagequeue.http.MessageQueueHttpServer;
import com.tutorials.messagequeue.support.ManualClock;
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
 * The produce and consume endpoints over real HTTP (com.sun.net.httpserver on
 * 127.0.0.1).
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
    private final ManualClock clock = new ManualClock(Instant.parse("2026-03-01T00:00:00Z"));
    private MessageQueueHttpServer server;
    private String base;

    /** Response status and parsed body. */
    private record Reply(int status, JsonNode body) {
    }

    @BeforeEach
    void start() throws Exception {
        server = new MessageQueueHttpServer(0, new Broker(clock));
        server.start();
        base = "http://127.0.0.1:" + server.port();
    }

    @AfterEach
    void stop() {
        server.stop();
    }

    private Reply send(String method, String path, String body) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(base + path))
                .timeout(Duration.ofSeconds(10))
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(body))
                .header("Content-Type", "application/json")
                .build();
        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
        return new Reply(response.statusCode(), JSON.readTree(response.body()));
    }

    @Test
    void produceThenConsumeThroughAGroup() throws Exception {
        assertEquals(201, send("POST", "/topics", "{\"name\":\"orders\",\"partitions\":2}").status());
        for (int i = 0; i < 4; i++) {
            Reply r = send("POST", "/topics/orders/records", "{\"key\":\"user-1\",\"value\":\"v" + i + "\"}");
            assertEquals(201, r.status());
            assertEquals(i, r.body().get("offset").asLong(), "one key, one partition, consecutive offsets");
        }
        assertEquals(201, send("POST", "/groups",
                "{\"groupId\":\"billing\",\"topics\":[\"orders\"],\"assignor\":\"range\"}").status());
        Reply joined = send("POST", "/groups/billing/members", "{\"memberId\":\"c1\"}");
        assertEquals(1, joined.body().get("generation").asInt());
        assertEquals(2, joined.body().get("partitions").size());

        Reply batch = send("POST", "/groups/billing/members/c1/poll", "{\"generation\":1,\"max\":3}");
        assertEquals(3, batch.body().size());
        assertEquals("v0", batch.body().get(0).get("value").asText());
        Reply committed = send("POST", "/groups/billing/members/c1/commit", "{\"generation\":1}");
        assertTrue(committed.body().toString().contains("3"));

        send("POST", "/groups/billing/members", "{\"memberId\":\"c2\"}");
        Reply stale = send("POST", "/groups/billing/members/c1/poll", "{\"generation\":1}");
        assertEquals(409, stale.status());
        assertEquals(2, stale.body().get("currentGeneration").asInt());
        Reply group = send("GET", "/groups/billing", null);
        assertEquals(2, group.body().get("members").size());
        assertEquals(2, group.body().get("generation").asInt());

        Reply direct = send("GET", "/topics/orders/partitions/" + batch.body().get(0).get("partition").asText()
                .replace("orders-", "") + "/records?offset=1&max=2", null);
        assertEquals(2, direct.body().size());
        assertEquals(1, direct.body().get(0).get("offset").asLong());
        Reply left = send("DELETE", "/groups/billing/members/c2", null);
        assertEquals(200, left.status());
        assertEquals(3, left.body().get("generation").asInt());
    }

    @Test
    void sqsStyleQueueOverHttp() throws Exception {
        assertEquals(201, send("POST", "/queues",
                "{\"name\":\"jobs\",\"visibilityTimeoutMs\":30000,\"maxReceiveCount\":1}").status());
        Reply sent = send("POST", "/queues/jobs/messages", "{\"body\":\"resize image 7\"}");
        assertEquals("jobs-1", sent.body().get("messageId").asText());
        Reply got = send("POST", "/queues/jobs/receive", "{\"max\":1}");
        String handle = got.body().get(0).get("receiptHandle").asText();
        assertEquals(0, send("POST", "/queues/jobs/receive", "{}").body().size());
        assertEquals(1, send("GET", "/queues/jobs", null).body().get("inFlight").asInt());
        clock.advance(Duration.ofSeconds(31));
        assertEquals(0, send("POST", "/queues/jobs/receive", "{}").body().size(), "moved to the DLQ");
        assertFalse(send("POST", "/queues/jobs/delete", "{\"receiptHandle\":\"" + handle + "\"}")
                .body().get("deleted").asBoolean());
        Reply dead = send("POST", "/queues/jobs-dlq/receive", "{}");
        assertEquals("resize image 7", dead.body().get(0).get("body").asText());
        assertTrue(send("POST", "/queues/jobs-dlq/delete",
                "{\"receiptHandle\":\"" + dead.body().get(0).get("receiptHandle").asText() + "\"}")
                .body().get("deleted").asBoolean());
    }

    @Test
    void errorsMapToStatusCodes() throws Exception {
        send("POST", "/topics", "{\"name\":\"t\",\"partitions\":1}");
        assertEquals(409, send("POST", "/topics", "{\"name\":\"t\",\"partitions\":1}").status());
        assertEquals(400, send("POST", "/topics", "{\"name\":\"u\",\"partitions\":1.5}").status());
        assertEquals(400, send("POST", "/topics", "{\"name\":\"u\"}").status());
        assertEquals(400, send("POST", "/topics/t/records", "{\"key\":7,\"value\":\"v\"}").status());
        assertEquals(400, send("POST", "/topics/t/records", "not json").status());
        assertEquals(404, send("POST", "/topics/nope/records", "{\"value\":\"v\"}").status());
        Reply range = send("GET", "/topics/t/partitions/0/records?offset=5", null);
        assertEquals(416, range.status());
        assertEquals(0, range.body().get("logEndOffset").asLong());
        assertEquals(400, send("POST", "/groups", "{\"groupId\":\"g\",\"topics\":[]}").status());
        assertEquals(404, send("POST", "/groups", "{\"groupId\":\"g\",\"topics\":[\"nope\"]}").status());
        send("POST", "/groups", "{\"groupId\":\"g\",\"topics\":[\"t\"]}");
        assertEquals(404, send("GET", "/groups/g/members/ghost", null).status());
        assertEquals(400, send("POST", "/groups", "{\"groupId\":\"h\",\"topics\":[\"t\"],\"assignor\":\"x\"}").status());
        assertEquals(404, send("GET", "/queues/nope", null).status());
        assertEquals(404, send("GET", "/nothing", null).status());
        assertEquals(200, send("POST", "/admin/retention", null).status());
    }
}
