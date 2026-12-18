package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tutorials.kafka.KafkaApplication;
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
 * The HTTP API end to end on a free port.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class HttpApiTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private final List<String> logLines = new CopyOnWriteArrayList<>();
    private final HttpClient http = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY)
            .connectTimeout(Duration.ofSeconds(5)).build();
    private KafkaApplication.Running app;
    private String base;

    @BeforeEach
    void start() throws Exception {
        app = KafkaApplication.start(0, 30_000_000, logLines::add);
        base = "http://127.0.0.1:" + app.server().port();
    }

    @AfterEach
    void stop() {
        app.stop();
    }

    private HttpResponse<String> call(String method, String path, String body, String requestId) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(10));
        if (requestId != null) {
            b.header("X-Request-Id", requestId);
        }
        b = body == null ? b.method(method, HttpRequest.BodyPublishers.noBody())
                : b.method(method, HttpRequest.BodyPublishers.ofString(body));
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private JsonNode ok(String method, String path, String body, int status) throws Exception {
        HttpResponse<String> r = call(method, path, body, null);
        assertEquals(status, r.statusCode(), method + " " + path + ": " + r.body());
        return JSON.readTree(r.body());
    }

    @Test
    void produceThenFetchReturnsRecordsInOffsetOrderForAKey() throws Exception {
        JsonNode p = ok("POST", "/topics/events/produce", "{\"acks\":\"all\",\"records\":[{\"key\":\"user-7\","
                + "\"value\":\"a\"},{\"key\":\"user-7\",\"value\":\"b\"},{\"key\":\"user-7\",\"value\":\"c\"}]}", 200);
        int partition = p.get("results").get(0).get("partition").asInt();
        for (int i = 0; i < 3; i++) {
            assertEquals(partition, p.get("results").get(i).get("partition").asInt(), "one key, one partition");
            assertEquals(i, p.get("results").get(i).get("offset").asInt());
        }
        JsonNode f = ok("GET", "/topics/events/partitions/" + partition + "/records?offset=1&max=10", null, 200);
        assertEquals(2, f.get("records").size());
        assertEquals("b", f.get("records").get(0).get("value").asText());
        assertEquals(3, f.get("highWatermark").asInt());
        JsonNode t = ok("GET", "/topics/events", null, 200);
        assertEquals(6, t.get("partitions").size());
        assertEquals(3, t.get("partitions").get(partition).get("isr").size());
    }

    @Test
    void aGroupSplitsPartitionsAndTracksLagAndCommits() throws Exception {
        for (int i = 0; i < 30; i++) {
            ok("POST", "/topics/events/produce", "{\"key\":\"k" + i + "\",\"value\":\"v" + i + "\"}", 200);
        }
        String a = ok("POST", "/groups/g/members", "{\"topics\":[\"events\"]}", 201).get("memberId").asText();
        String b = ok("POST", "/groups/g/members", "{\"topics\":[\"events\"]}", 201).get("memberId").asText();
        JsonNode group = ok("GET", "/groups/g", null, 200);
        assertEquals(3, group.get("members").get(a).size());
        assertEquals(3, group.get("members").get(b).size());
        assertEquals(30, group.get("totalLag").asInt());
        int got = 0;
        for (String m : List.of(a, b)) {
            got += ok("POST", "/groups/g/members/" + m + "/poll", "{\"max\":100}", 200).get("records").size();
            ok("POST", "/groups/g/members/" + m + "/commit", "{}", 200);
        }
        assertEquals(30, got);
        assertEquals(0, ok("GET", "/groups/g", null, 200).get("totalLag").asInt());
        String metrics = call("GET", "/metrics", null, null).body();
        assertTrue(metrics.contains("kafka_consumer_group_lag{group=\"g\"} 0"), metrics);
        assertTrue(metrics.contains("kafka_consumer_lag{"), metrics);
        ok("DELETE", "/groups/g/members/" + a, null, 200);
        assertEquals(6, ok("GET", "/groups/g", null, 200).get("members").get(b).size());
    }

    @Test
    void uncommittedRecordsAreDeliveredAgainAfterARebalance() throws Exception {
        for (int i = 0; i < 12; i++) {
            ok("POST", "/topics/events/produce", "{\"key\":\"k" + i + "\",\"value\":\"v" + i + "\"}", 200);
        }
        String a = ok("POST", "/groups/r/members", "{\"topics\":[\"events\"]}", 201).get("memberId").asText();
        assertEquals(12, ok("POST", "/groups/r/members/" + a + "/poll", "{}", 200).get("records").size());
        ok("DELETE", "/groups/r/members/" + a, null, 200); // left without committing
        String b = ok("POST", "/groups/r/members", "{\"topics\":[\"events\"]}", 201).get("memberId").asText();
        assertEquals(12, ok("POST", "/groups/r/members/" + b + "/poll", "{}", 200).get("records").size());
    }

    @Test
    void aZombieCommitIsRefused() throws Exception {
        String a = ok("POST", "/groups/z/members", "{\"topics\":[\"events\"]}", 201).get("memberId").asText();
        ok("POST", "/groups/z/members", "{\"topics\":[\"events\"]}", 201);
        JsonNode mine = ok("POST", "/groups/z/members/" + a + "/poll", "{}", 200).get("assignment");
        String notMine = null;
        for (int p = 0; p < 6; p++) {
            boolean owned = false;
            for (JsonNode n : mine) {
                owned |= n.asText().equals("events-" + p);
            }
            if (!owned) {
                notMine = "events-" + p;
                break;
            }
        }
        HttpResponse<String> r = call("POST", "/groups/z/members/" + a + "/commit",
                "{\"offsets\":{\"" + notMine + "\":5}}", null);
        assertEquals(409, r.statusCode(), r.body());
        assertTrue(call("GET", "/metrics", null, null).body().contains("kafka_commits_refused_total 1"));
    }

    @Test
    void acksAllSurvivesABrokerCrashButNotTwo() throws Exception {
        JsonNode crash = ok("POST", "/brokers/1/crash", null, 200);
        assertTrue(crash.get("underReplicatedPartitions").asInt() > 0);
        ok("POST", "/topics/events/produce", "{\"acks\":\"all\",\"key\":\"x\",\"value\":\"1\"}", 200);
        ok("POST", "/brokers/2/crash", null, 200);
        HttpResponse<String> r = call("POST", "/topics/events/produce", "{\"acks\":\"all\",\"key\":\"x\","
                + "\"value\":\"2\"}", null);
        assertEquals(503, r.statusCode());
        assertTrue(r.body().contains("NOT_ENOUGH_REPLICAS"), r.body());
        ok("POST", "/topics/events/produce", "{\"acks\":\"1\",\"key\":\"x\",\"value\":\"3\"}", 200);
        ok("POST", "/brokers/1/restart", null, 200);
        ok("POST", "/brokers/2/restart", null, 200);
        assertEquals(0, ok("GET", "/brokers", null, 200).get("underReplicatedPartitions").asInt());
    }

    @Test
    void addingPartitionsIsVisible() throws Exception {
        ok("POST", "/topics", "{\"name\":\"orders\",\"partitions\":6}", 201);
        assertEquals(8, ok("POST", "/topics/orders/partitions", "{\"total\":8}", 200).get("partitions").size());
        assertEquals(400, call("POST", "/topics/orders/partitions", "{\"total\":4}", null).statusCode());
        assertEquals(409, call("POST", "/topics", "{\"name\":\"orders\"}", null).statusCode());
    }

    @Test
    void badRequestsGetClearErrors() throws Exception {
        assertEquals(404, call("GET", "/nope", null, null).statusCode());
        assertEquals(404, call("GET", "/topics/missing", null, null).statusCode());
        assertEquals(405, call("GET", "/topics/events/produce", null, null).statusCode());
        assertEquals(400, call("POST", "/topics/events/produce", "{\"acks\":\"2\",\"value\":\"x\"}", null)
                .statusCode());
        assertEquals(400, call("POST", "/topics/events/produce", "{not json", null).statusCode());
        assertEquals(404, call("POST", "/groups/none/members/m/poll", "{}", null).statusCode());
        assertEquals(400, call("GET", "/topics/events/partitions/0/records?offset=99", null, null).statusCode());
    }

    @Test
    void requestIdsAreEchoedAndLoggedAsJson() throws Exception {
        HttpResponse<String> r = call("GET", "/health", null, "trace-123");
        assertEquals("trace-123", r.headers().firstValue("X-Request-Id").orElseThrow());
        HttpResponse<String> generated = call("GET", "/health", null, "bad id with spaces");
        assertTrue(generated.headers().firstValue("X-Request-Id").orElseThrow().startsWith("req-"));
        JsonNode line = JSON.readTree(logLines.stream().filter(l -> l.contains("trace-123")).findFirst().orElseThrow());
        assertEquals("GET /health", line.get("route").asText());
        assertEquals(200, line.get("status").asInt());
        assertTrue(line.has("latencyMs"));
    }
}
