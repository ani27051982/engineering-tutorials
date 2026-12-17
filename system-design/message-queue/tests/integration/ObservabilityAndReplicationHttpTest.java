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
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Going deeper over real HTTP: {@code GET /metrics}, request ids in structured logs, the
 * replicated cluster API (acks, min.insync.replicas, failover, idempotent retries) and
 * the segment index lookups.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class ObservabilityAndReplicationHttpTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final HttpClient client = HttpClient.newBuilder()
            .proxy(HttpClient.Builder.NO_PROXY)
            .connectTimeout(Duration.ofSeconds(5))
            .build();
    private final ManualClock clock = new ManualClock(Instant.parse("2026-03-01T00:00:00Z"));
    private final List<String> logLines = new CopyOnWriteArrayList<>();
    private MessageQueueHttpServer server;
    private String base;

    private record Reply(int status, String text, HttpResponse<String> raw) {
        JsonNode json() throws Exception {
            return JSON.readTree(text);
        }
    }

    @BeforeEach
    void start() throws Exception {
        server = new MessageQueueHttpServer(0, new Broker(clock), logLines::add);
        server.start();
        base = "http://127.0.0.1:" + server.port();
    }

    @AfterEach
    void stop() {
        server.stop();
    }

    private Reply send(String method, String path, String body, String... headers) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path))
                .timeout(Duration.ofSeconds(10))
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(body));
        if (headers.length > 0) {
            b.headers(headers);
        }
        HttpResponse<String> r = client.send(b.build(), HttpResponse.BodyHandlers.ofString());
        return new Reply(r.statusCode(), r.body(), r);
    }

    private String metrics() throws Exception {
        Reply r = send("GET", "/metrics", null);
        assertEquals(200, r.status());
        assertTrue(r.raw().headers().firstValue("Content-Type").orElse("").startsWith("text/plain"));
        return r.text();
    }

    @Test
    void metricsCountProduceAndFetchAndReportConsumerLag() throws Exception {
        send("POST", "/topics", "{\"name\":\"orders\",\"partitions\":1}");
        for (int i = 0; i < 5; i++) {
            assertEquals(201, send("POST", "/topics/orders/records", "{\"value\":\"v" + i + "\"}").status());
        }
        assertEquals(404, send("POST", "/topics/nope/records", "{\"value\":\"v\"}").status());
        send("POST", "/groups", "{\"groupId\":\"billing\",\"topics\":[\"orders\"]}");
        send("POST", "/groups/billing/members", "{\"memberId\":\"c1\"}");
        assertEquals(2, send("POST", "/groups/billing/members/c1/poll", "{\"generation\":1,\"max\":2}")
                .json().size());
        send("POST", "/groups/billing/members/c1/commit", "{\"generation\":1}");
        send("GET", "/topics/orders/partitions/0/records?offset=0&max=10", null);

        String m = metrics();
        assertTrue(m.contains("mq_produce_requests_total{result=\"ok\"} 5\n"), m);
        assertTrue(m.contains("mq_produce_requests_total{result=\"error\"} 1\n"));
        assertTrue(m.contains("mq_fetch_requests_total{result=\"ok\"} 2\n"));
        assertTrue(m.contains("mq_records_fetched_total 7\n"), "2 polled + 5 read directly");
        assertTrue(m.contains("mq_consumer_lag{group=\"billing\",partition=\"orders-0\"} 3\n"), "5 - committed 2");
        assertTrue(m.contains("mq_log_end_offset{partition=\"orders-0\"} 5\n"));
        assertTrue(m.contains("mq_request_latency_seconds_count{op=\"produce\"} 6\n"));
        assertTrue(m.contains("mq_request_latency_quantile_seconds{op=\"produce\",quantile=\"0.99\"}"));
        assertTrue(m.contains("mq_under_replicated_partitions 0\n"));
    }

    @Test
    void everyRequestGetsAnIdAndOneStructuredLogLine() throws Exception {
        Reply mine = send("GET", "/topics", null, "X-Request-Id", "trace-42");
        assertEquals("trace-42", mine.raw().headers().firstValue("X-Request-Id").orElseThrow());
        Reply generated = send("POST", "/topics/nope/records", "{\"value\":\"v\"}");
        String id = generated.raw().headers().firstValue("X-Request-Id").orElseThrow();
        assertTrue(id.startsWith("req-"), id);
        Reply hostile = send("GET", "/topics", null, "X-Request-Id", "has spaces and \"quotes\"");
        assertTrue(hostile.raw().headers().firstValue("X-Request-Id").orElseThrow().startsWith("req-"),
                "untrusted ids are replaced, not logged");

        assertEquals(3, logLines.size());
        JsonNode first = JSON.readTree(logLines.get(0));
        assertEquals("trace-42", first.get("requestId").asText());
        assertEquals("INFO", first.get("level").asText());
        assertEquals("2026-03-01T00:00:00Z", first.get("ts").asText(), "the injected clock");
        JsonNode second = JSON.readTree(logLines.get(1));
        assertEquals(id, second.get("requestId").asText());
        assertEquals(404, second.get("status").asInt());
        assertEquals("WARN", second.get("level").asText());
        assertEquals("produce", second.get("op").asText());
        assertTrue(second.get("latencyMs").asDouble() >= 0);
    }

    @Test
    void replicatedTopicAcksMinInsyncAndFailover() throws Exception {
        Reply created = send("POST", "/cluster/topics",
                "{\"name\":\"payments\",\"partitions\":1,\"replicationFactor\":3,\"minInsyncReplicas\":2}");
        assertEquals(201, created.status());
        assertEquals("[0,1,2]", created.json().get("partitions").get(0).get("isr").toString());

        Reply all = send("POST", "/cluster/topics/payments/records", "{\"key\":\"a\",\"value\":\"p1\",\"acks\":\"all\"}");
        assertEquals(201, all.status());
        assertEquals(1, all.json().get("highWatermark").asLong());

        Reply one = send("POST", "/cluster/topics/payments/records", "{\"key\":\"a\",\"value\":\"p2\",\"acks\":1}");
        assertEquals(201, one.status());
        assertEquals(1, one.json().get("highWatermark").asLong(), "acks=1 answers before followers copy");
        assertEquals(1, send("GET", "/cluster/topics/payments/partitions/0/records?offset=0", null).json().size(),
                "consumers only see committed records");
        send("POST", "/cluster/replicate", null);
        send("POST", "/cluster/replicate", null);
        assertEquals(2, send("GET", "/cluster/topics/payments/partitions/0/records", null).json().size());

        assertEquals(200, send("POST", "/cluster/brokers/1/crash", null).status());
        assertTrue(metrics().contains("mq_under_replicated_partitions 1\n"));
        send("POST", "/cluster/brokers/2/crash", null);
        Reply refused = send("POST", "/cluster/topics/payments/records", "{\"value\":\"p3\",\"acks\":\"all\"}");
        assertEquals(503, refused.status());
        assertEquals("NOT_ENOUGH_REPLICAS", refused.json().get("error").asText());

        send("POST", "/cluster/brokers/0/crash", null);
        assertEquals(503, send("GET", "/cluster/topics/payments/partitions/0/records", null).status(), "offline");
        assertTrue(metrics().contains("mq_offline_partitions 1\n"));
        send("POST", "/cluster/brokers/0/restart", "{\"diskLost\":false}");
        send("POST", "/cluster/brokers/1/restart", "{}");
        send("POST", "/cluster/brokers/2/restart", "{}");
        send("POST", "/cluster/replicate", null);
        send("POST", "/cluster/replicate", null);
        JsonNode state = send("GET", "/cluster/topics/payments", null).json().get("partitions").get(0);
        assertEquals(0, state.get("leader").asInt());
        assertEquals(1, state.get("leaderEpoch").asInt());
        assertEquals("[0,1,2]", state.get("isr").toString());
        assertFalse(state.get("underReplicated").asBoolean());
        JsonNode cluster = send("GET", "/cluster", null).json();
        assertEquals(0, cluster.get("offlinePartitions").asInt());
        assertEquals(3, cluster.get("brokers").size());
    }

    @Test
    void idempotentProducerRetryOverHttpIsADuplicateNotASecondRecord() throws Exception {
        send("POST", "/cluster/topics", "{\"name\":\"ledger\",\"partitions\":1}");
        long pid = send("POST", "/cluster/producers", null).json().get("producerId").asLong();
        String body = "{\"value\":\"debit 10\",\"producerId\":" + pid + ",\"sequence\":0}";
        Reply first = send("POST", "/cluster/topics/ledger/records", body);
        Reply retry = send("POST", "/cluster/topics/ledger/records", body);
        assertEquals(201, retry.status());
        assertTrue(retry.json().get("duplicate").asBoolean());
        assertEquals(first.json().get("offset").asLong(), retry.json().get("offset").asLong());
        Reply gap = send("POST", "/cluster/topics/ledger/records",
                "{\"value\":\"x\",\"producerId\":" + pid + ",\"sequence\":5}");
        assertEquals(409, gap.status());
        assertEquals("OUT_OF_ORDER_SEQUENCE", gap.json().get("error").asText());
        assertEquals(1, send("GET", "/cluster/topics/ledger/partitions/0/records", null).json().size());
    }

    @Test
    void offsetsByTimestampAndIndexLookup() throws Exception {
        send("POST", "/topics", "{\"name\":\"clicks\",\"partitions\":1,\"segmentBytes\":50}");
        for (int i = 0; i < 12; i++) {
            send("POST", "/topics/clicks/records", "{\"value\":\"click-" + i + "\"}"); // 7 or 8 bytes
            clock.advance(Duration.ofSeconds(10));
        }
        long t5 = Instant.parse("2026-03-01T00:00:50Z").toEpochMilli();
        JsonNode at = send("GET", "/topics/clicks/partitions/0/offsets?timestamp=" + t5, null).json();
        assertEquals(5, at.get("offset").asLong());
        JsonNode future = send("GET", "/topics/clicks/partitions/0/offsets?timestamp=" + (t5 + 3_600_000), null)
                .json();
        assertTrue(future.get("offset").isNull());
        JsonNode idx = send("GET", "/topics/clicks/partitions/0/index?offset=9", null).json();
        assertEquals("00000000000000000007.log", idx.get("segmentFile").asText());
        assertEquals(416, send("GET", "/topics/clicks/partitions/0/index?offset=99", null).status());
    }
}
