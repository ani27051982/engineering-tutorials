package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tutorials.kafka.KafkaApplication;
import com.tutorials.kafka.broker.Acks;
import com.tutorials.kafka.http.KafkaHttpServer;
import com.tutorials.kafka.http.LogService;
import com.tutorials.kafka.metrics.Metrics;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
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
        JsonNode line = JSON.readTree(logLine("trace-123"));
        assertEquals("GET /health", line.get("route").asText());
        assertEquals(200, line.get("status").asInt());
        assertTrue(line.has("latencyMs"));
    }

    /** Waits for the log line of a request: it is written after the answer has gone out. */
    private String logLine(String requestId) {
        long deadline = System.nanoTime() + 10_000_000_000L;
        while (System.nanoTime() < deadline) {
            for (String l : logLines) {
                if (l.contains(requestId)) {
                    return l;
                }
            }
            Thread.onSpinWait();
        }
        throw new AssertionError("no log line for " + requestId);
    }

    /** Sends a request line exactly as given and returns the status line. */
    private String raw(String request) throws Exception {
        try (Socket s = new Socket("127.0.0.1", app.server().port())) {
            s.setSoTimeout(10_000);
            s.getOutputStream().write((request + " HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n")
                    .getBytes(StandardCharsets.US_ASCII));
            return new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.US_ASCII)).readLine();
        }
    }

    @Test
    void aProduceOfMoreRecordsThanOneReplicaFetchIsCommitted() throws Exception {
        StringBuilder b = new StringBuilder("{\"records\":[");
        for (int i = 0; i < 10_000; i++) {
            b.append(i == 0 ? "" : ",").append("{\"key\":\"k\",\"value\":\"").append(i).append("\"}");
        }
        ok("POST", "/topics/events/produce", b.append("]}").toString(), 200);
        for (JsonNode p : ok("GET", "/topics/events", null, 200).get("partitions")) {
            assertEquals(p.get("logEndOffset").asInt(), p.get("highWatermark").asInt());
        }
    }

    @Test
    void aRestartedBrokerCatchesUpHoweverMuchItMissed() throws Exception {
        ok("POST", "/brokers/2/crash", null, 200);
        List<LogService.Produce> batch = Collections.nCopies(5_000, new LogService.Produce("k", "v", -1));
        for (int i = 0; i < 3; i++) {
            app.service().produce("events", batch, Acks.ALL);
        }
        assertEquals(0, ok("POST", "/brokers/2/restart", null, 200).get("underReplicatedPartitions").asInt());
    }

    @Test
    void anOldOwnerCannotCommitUnderTheEagerProtocol() throws Exception {
        String join = "{\"topics\":[\"events\"],\"assignor\":\"range\",\"protocol\":\"eager\"}";
        ok("POST", "/topics/events/produce", "{\"partition\":5,\"value\":\"x\"}", 200);
        String a = ok("POST", "/groups/e/members", join, 201).get("memberId").asText();
        String b = ok("POST", "/groups/e/members", join, 201).get("memberId").asText();
        String commit = "{\"offsets\":{\"events-5\":%d}}";
        ok("POST", "/groups/e/members/" + b + "/commit", commit.formatted(1), 200);
        ok("POST", "/groups/e/members/" + a + "/commit", commit.formatted(0), 409);
        assertEquals(0, ok("GET", "/groups/e", null, 200).get("totalLag").asInt());
    }

    @Test
    void aTopicNamedTwiceInAJoinCountsOnce() throws Exception {
        ok("POST", "/topics", "{\"name\":\"a\",\"partitions\":3}", 201);
        ok("POST", "/topics/a/produce", "{\"partition\":1,\"value\":\"x\"}", 200);
        ok("POST", "/groups/d/members", "{\"topics\":[\"events\",\"a\",\"a\"],\"assignor\":\"range\","
                + "\"protocol\":\"eager\"}", 201);
        ok("POST", "/groups/d/members", "{\"topics\":[\"a\",\"events\"]}", 201); // the same topics
        JsonNode g = ok("GET", "/groups/d", null, 200);
        List<String> owned = new ArrayList<>();
        g.get("members").forEach(m -> m.forEach(tp -> owned.add(tp.asText())));
        assertEquals(9, owned.size(), owned.toString());
        assertEquals(9, new HashSet<>(owned).size(), owned.toString());
        assertEquals(1, g.get("totalLag").asInt());
        List<String> lag = call("GET", "/metrics", null, null).body().lines()
                .filter(l -> l.startsWith("kafka_consumer_lag{")).toList();
        assertEquals(9, lag.size());
        assertEquals(400, call("POST", "/groups/d/members", "{\"topics\":[\"a\"]}", null).statusCode());
    }

    @Test
    void bodiesThatWouldBeMisreadAreRefused() throws Exception {
        for (String body : List.of("", "{}", "{\"record\":[{\"value\":\"x\"}]}", "{\"records\":{\"value\":\"x\"}}",
                "{\"records\":null}", "{\"records\":[{}]}", "{\"value\":\"x\",\"partition\":4294967297}")) {
            assertEquals(400, call("POST", "/topics/events/produce", body, null).statusCode(), body);
        }
        for (JsonNode p : ok("GET", "/topics/events", null, 200).get("partitions")) {
            assertEquals(0, p.get("logEndOffset").asInt(), "nothing was written");
        }
        assertEquals(400, call("POST", "/topics", "{\"name\":\"b\",\"partitions\":4294967298}", null).statusCode());
        assertEquals(400, call("POST", "/topics/events/partitions", "{\"total\":4294967304}", null).statusCode());
        ok("POST", "/topics/events/produce", "{\"key\":\"k\",\"value\":null}", 200); // a tombstone on purpose
        String m = ok("POST", "/groups/c/members", "{\"topics\":[\"events\"]}", 201).get("memberId").asText();
        ok("POST", "/groups/c/members/" + m + "/poll", "{}", 200);
        ok("POST", "/groups/c/members/" + m + "/commit", "{\"offsets\":[\"events-0\"]}", 400);
        assertEquals(1, ok("GET", "/groups/c", null, 200).get("totalLag").asInt(), "nothing was committed");
    }

    @Test
    void aBodyOverTheLimitIsAnsweredWith413() throws Exception {
        assertEquals(413, call("POST", "/topics/events/produce", " ".repeat(9_000_000), null).statusCode());
        ok("GET", "/health", null, 200);
    }

    @Test
    void unknownPathsShareOneMetricLabel() throws Exception {
        for (int i = 0; i < 300; i++) {
            call(i % 2 == 0 ? "GET" : "M" + i, "/x" + i, null, null);
        }
        List<String> routes = call("GET", "/metrics", null, null).body().lines()
                .filter(l -> l.startsWith("kafka_http_request_seconds_count{"))
                .map(l -> l.substring(l.indexOf('{'), l.indexOf('}') + 1)).toList();
        assertEquals(List.of("{route=\"other\"}"), routes);
        assertEquals(405, call("DELETE", "/health", null, null).statusCode());
        assertEquals(404, call("GET", "/metrics/x", null, null).statusCode());
    }

    @Test
    void oddRequestTargetsAreAnsweredAndTheServerLivesOn() throws Exception {
        assertTrue(raw("GET //").contains(" 400 "));
        assertTrue(raw("GET /%2F").contains(" 404 "));
        assertTrue(raw("GET /x" + "/".repeat(150_000) + "y").contains(" 404 "), "in time, not after a minute");
        ok("GET", "/health", null, 200);
    }

    @Test
    void aBugInAHandlerIsAnsweredWith500AndLogged() throws Exception {
        KafkaHttpServer broken = new KafkaHttpServer(0, null, new Metrics(), logLines::add); // no service: NPE
        broken.start();
        try {
            base = "http://127.0.0.1:" + broken.port();
            HttpResponse<String> r = call("GET", "/topics", null, "boom");
            assertEquals(500, r.statusCode());
            assertEquals("{\"error\":\"internal error\"}", r.body());
        } finally {
            broken.stop();
        }
        String line = logLine("boom");
        assertTrue(line.contains("NullPointerException"), line);
    }

    @Test
    void theMaintenanceTimerCompactsTheOffsetsLog() throws Exception {
        app.stop();
        app = KafkaApplication.start(0, 30_000_000, 20, logLines::add);
        LogService s = app.service();
        String m = (String) s.join("g", List.of("events"), null, null).get("memberId");
        for (int i = 0; i < 5_000; i++) { // several 64 KB segments
            s.commit("g", m, Map.of("events-0", (long) i));
        }
        long deadline = System.nanoTime() + 20_000_000_000L;
        while (s.offsetRecords() >= 5_000 && System.nanoTime() < deadline) {
            Thread.onSpinWait();
        }
        assertTrue(s.offsetRecords() < 5_000, "left: " + s.offsetRecords());
        assertTrue(s.describe("g").toString().contains("committed=4999"));
    }

    @Test
    void topicsAndGroupsThatCallersCreateAreBounded() throws Exception {
        for (int i = 0; i < 9; i++) {
            ok("POST", "/topics", "{\"name\":\"t" + i + "\",\"partitions\":1024}", 201);
        }
        ok("POST", "/topics", "{\"name\":\"t9\",\"partitions\":1024}", 409); // 10,000 partitions at most
        ok("POST", "/topics/events/partitions", "{\"total\":800}", 409);
        for (int i = 0; i < 1_000; i++) {
            app.service().join("g" + i, List.of("events"), null, null);
        }
        ok("POST", "/groups/one-more/members", "{\"topics\":[\"events\"]}", 409);
        ok("POST", "/groups/g0/members", "{\"topics\":[\"events\"]}", 201);
    }

    /** Takes as long as the server gives a request to arrive (10 s); waits for the answer, not for a fixed time. */
    @Test
    void clientsThatNeverSendTheirBodyDoNotHoldEveryThreadForEver() throws Exception {
        List<Socket> stalled = new ArrayList<>();
        try {
            for (int i = 0; i < 16; i++) { // as many as the server has threads
                Socket s = new Socket("127.0.0.1", app.server().port());
                stalled.add(s);
                s.getOutputStream().write("POST /topics/events/produce HTTP/1.1\r\nHost: x\r\nContent-Length: 50\r\n\r\n{"
                        .getBytes(StandardCharsets.US_ASCII));
            }
            HttpRequest health = HttpRequest.newBuilder(URI.create(base + "/health")).timeout(Duration.ofSeconds(60)).build();
            assertEquals(200, http.send(health, HttpResponse.BodyHandlers.ofString()).statusCode());
        } finally {
            for (Socket s : stalled) {
                s.close();
            }
        }
    }
}
