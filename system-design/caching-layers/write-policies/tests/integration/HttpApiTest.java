package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tutorials.writepolicies.WritePoliciesService;
import com.tutorials.writepolicies.db.LatencyModel;
import com.tutorials.writepolicies.http.ItemsHttpServer;
import com.tutorials.writepolicies.metrics.Metrics;
import com.tutorials.writepolicies.policy.Settings;
import com.tutorials.writepolicies.support.TimeSource;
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
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The HTTP API over a real socket (port 0). The background pump is NOT started, so
 * write-back records stay dirty until a test flushes them or crashes their node: every
 * test is deterministic.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class HttpApiTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private WritePoliciesService service;
    private ItemsHttpServer server;
    private Metrics metrics;
    private final List<String> log = new CopyOnWriteArrayList<>();
    private final HttpClient http = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY)
            .connectTimeout(Duration.ofSeconds(5)).build();
    private String base;

    @BeforeEach
    void start() throws Exception {
        metrics = new Metrics();
        WritePoliciesService.Config config = new WritePoliciesService.Config(new Settings(), LatencyModel.fixed(), 3,
                1_000, 1_000);
        service = new WritePoliciesService(config, TimeSource.system(), metrics, log::add);
        server = new ItemsHttpServer(0, service, metrics, log::add);
        server.start();
        base = "http://127.0.0.1:" + server.port();
    }

    @AfterEach
    void stop() {
        server.stop();
        service.stop();
    }

    private HttpResponse<String> call(String method, String path, String body, String requestId) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(10));
        if (requestId != null) {
            b.header("X-Request-Id", requestId);
        }
        b.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> call(String method, String path, String body) throws Exception {
        return call(method, path, body, null);
    }

    private JsonNode json(HttpResponse<String> r) throws Exception {
        return JSON.readTree(r.body());
    }

    @Test
    void putThenGetReturnsTheWriteWithItsVersionSourceAndNode() throws Exception {
        HttpResponse<String> put = call("PUT", "/items/a?policy=write-through", "{\"value\":\"blue\"}");
        assertEquals(200, put.statusCode(), put.body());
        JsonNode w = json(put);
        assertEquals("db+cache", w.get("source").asText());
        assertTrue(w.get("node").asText().startsWith("cache-"));
        HttpResponse<String> get = call("GET", "/items/a?policy=write-through", null);
        assertEquals(200, get.statusCode());
        JsonNode r = json(get);
        assertEquals("blue", r.get("value").asText());
        assertEquals(w.get("version").asLong(), r.get("version").asLong());
        assertEquals("cache", r.get("source").asText());
        assertEquals("write-through", r.get("policy").asText());
    }

    @Test
    void cacheAsideIsTheDefaultPolicyAndMissesThenHits() throws Exception {
        call("PUT", "/items/b", "{\"value\":\"red\"}");
        assertEquals("db", json(call("GET", "/items/b", null)).get("source").asText());
        JsonNode hit = json(call("GET", "/items/b", null));
        assertEquals("cache", hit.get("source").asText());
        assertEquals("cache-aside", hit.get("policy").asText());
    }

    @Test
    void aliasesSelectTheSamePolicy() throws Exception {
        assertEquals("write-back", json(call("PUT", "/items/c?policy=write-behind", "{\"value\":\"x\"}"))
                .get("policy").asText());
        assertEquals("read-through", json(call("PUT", "/items/c?policy=write-around", "{\"value\":\"x\"}"))
                .get("policy").asText());
    }

    @Test
    void writeBackAcknowledgesBeforeTheDatabaseHasTheWriteAndFlushWritesIt() throws Exception {
        JsonNode w = json(call("PUT", "/items/d?policy=write-back", "{\"value\":\"x\"}"));
        assertEquals("cache-dirty", w.get("source").asText());
        assertEquals(0, service.databaseVersion("write-back", "d"));
        assertEquals(1, json(call("GET", "/stats?policy=write-back", null)).get("dirtyEntries").asInt());
        assertEquals(1, json(call("POST", "/admin/flush?policy=write-back", "")).get("rowsWritten").asInt());
        assertEquals(w.get("version").asLong(), service.databaseVersion("write-back", "d"));
    }

    @Test
    void aCrashLosesWriteBackRecordsUnlessLoggedOrReplicated() throws Exception {
        for (String policy : List.of("write-back", "write-back-wal", "write-back-replicated")) {
            String node = json(call("PUT", "/items/e?policy=" + policy, "{\"value\":\"x\"}")).get("node").asText();
            assertEquals(200, call("POST", "/admin/nodes/" + node + "/crash?policy=" + policy, null).statusCode());
            call("POST", "/admin/nodes/" + node + "/detect?policy=" + policy, null);
            call("POST", "/admin/nodes/" + node + "/restart?policy=" + policy, null);
            HttpResponse<String> get = call("GET", "/items/e?policy=" + policy, null);
            if (policy.equals("write-back")) {
                assertEquals(404, get.statusCode(), "the acknowledged write is gone: " + get.body());
            } else {
                assertEquals(200, get.statusCode(), policy + ": " + get.body());
                assertEquals("x", json(get).get("value").asText());
            }
        }
    }

    @Test
    void aDatabaseOutageServesCachedItemsAndRefusesTheRest() throws Exception {
        call("PUT", "/items/f", "{\"value\":\"x\"}");
        call("GET", "/items/f", null);
        call("POST", "/admin/db?policy=cache-aside", "{\"down\":true}");
        assertEquals(200, call("GET", "/items/f", null).statusCode(), "cached: still served");
        HttpResponse<String> miss = call("GET", "/items/g", null);
        assertEquals(503, miss.statusCode());
        assertTrue(miss.headers().firstValue("Retry-After").isPresent());
        assertEquals(503, call("PUT", "/items/f", "{\"value\":\"y\"}").statusCode());
        call("POST", "/admin/db?policy=cache-aside", "{\"down\":false}");
        assertEquals(200, call("PUT", "/items/f", "{\"value\":\"y\"}").statusCode());
    }

    @Test
    void badRequestsGetClearStatusCodes() throws Exception {
        assertEquals(404, call("GET", "/items/never-written", null).statusCode());
        assertEquals(400, call("GET", "/items/a?policy=write-sideways", null).statusCode());
        assertEquals(400, call("PUT", "/items/a", "{\"value\":42}").statusCode());
        assertEquals(400, call("PUT", "/items/a", "not json").statusCode());
        assertEquals(400, call("GET", "/items/bad%20id", null).statusCode());
        assertEquals(400, call("GET", "/items/a?policy=cache-aside-set", null).statusCode(),
                "bug variants are not served");
        assertEquals(405, call("DELETE", "/items/a", null).statusCode());
        assertEquals(404, call("GET", "/nothing", null).statusCode());
        assertEquals(404, call("POST", "/admin/nodes/cache-9/crash", null).statusCode());
    }

    @Test
    void requestIdsAreEchoedOrGeneratedAndLogged() throws Exception {
        HttpResponse<String> mine = call("GET", "/health", null, "abc-123");
        assertEquals("abc-123", mine.headers().firstValue("X-Request-Id").orElseThrow());
        HttpResponse<String> generated = call("GET", "/health", null);
        assertTrue(generated.headers().firstValue("X-Request-Id").orElseThrow().startsWith("req-"));
        JsonNode line = JSON.readTree(log.stream().filter(l -> l.contains("abc-123")).findFirst().orElseThrow());
        assertEquals("request", line.get("msg").asText());
        assertEquals("/health", line.get("path").asText());
        assertEquals(200, line.get("status").asInt());
    }

    @Test
    void metricsCountRequestsByPolicyOperationAndResult() throws Exception {
        call("PUT", "/items/h?policy=write-back", "{\"value\":\"x\"}");
        call("GET", "/items/h?policy=write-back", null);
        call("GET", "/items/never?policy=write-back", null);
        String text = call("GET", "/metrics", null).body();
        assertTrue(text.contains("cache_requests_total{policy=\"write-back\",op=\"write\",result=\"ok\"} 1\n"), text);
        assertTrue(text.contains("cache_requests_total{policy=\"write-back\",op=\"read\",result=\"ok\"} 1\n"), text);
        assertTrue(text.contains("cache_requests_total{policy=\"write-back\",op=\"read\",result=\"not_found\"} 1\n"));
        assertTrue(text.contains("cache_served_total{policy=\"write-back\",op=\"write\",source=\"cache-dirty\"} 1\n"));
        assertTrue(text.contains("cache_dirty_entries{policy=\"write-back\"} 1\n"), text);
        assertTrue(text.contains("cache_stale_reads_total{policy=\"write-back\"} 0\n"));
        assertTrue(text.contains("db_rows_written_total{policy=\"write-back\"} 0\n"), "nothing flushed yet");
        assertTrue(text.contains("cache_request_latency_seconds_count{policy=\"write-back\",op=\"read\"} 2\n"), text);
    }

    @Test
    void bugAdminCallsClosedTheConnectionWithoutAnAnswerWhenTheDatabaseWasDown() throws Exception {
        String replicated = "?policy=write-back-replicated";
        String node = json(call("PUT", "/items/i" + replicated, "{\"value\":\"x\"}")).get("node").asText();
        call("POST", "/admin/db" + replicated, "{\"down\":true}");
        HttpResponse<String> flush = call("POST", "/admin/flush" + replicated, null);
        assertEquals(503, flush.statusCode(), flush.body());
        assertTrue(flush.headers().firstValue("Retry-After").isPresent());
        assertTrue(json(flush).get("error").asText().contains("database unavailable"));
        assertEquals(409, call("POST", "/admin/nodes/" + node + "/detect" + replicated, null).statusCode(),
                "the node still answers");
        JsonNode crash = json(call("POST", "/admin/nodes/" + node + "/crash" + replicated, null));
        assertEquals(1, crash.get("lostDirtyRecordsUnlessLoggedOrReplicated").asInt());
        assertEquals(503, call("POST", "/admin/nodes/" + node + "/detect" + replicated, null).statusCode());
        assertEquals(503, call("POST", "/admin/nodes/" + node + "/restart" + replicated, null).statusCode());
        call("POST", "/admin/db" + replicated, "{\"down\":false}");
        assertEquals(1, json(call("POST", "/admin/nodes/" + node + "/detect" + replicated, null))
                .get("replicaRowsWritten").asInt(), "the refused calls lost nothing");
        assertEquals("x", json(call("GET", "/items/i" + replicated, null)).get("value").asText());
    }

    @Test
    void bugAnUnexpectedErrorClosedTheConnectionWithoutAnAnswer() throws Exception {
        Supplier<List<Metrics.Sample>> broken = () -> {
            throw new IllegalStateException("no such sensor");
        };
        metrics.gauge("broken", "a gauge with a bug", broken);
        HttpResponse<String> r = call("GET", "/metrics", null, "broken-1");
        assertEquals(500, r.statusCode());
        assertEquals("internal error", json(r).get("error").asText());
        JsonNode line = JSON.readTree(log.stream().filter(l -> l.contains("broken-1")).findFirst().orElseThrow());
        assertEquals(500, line.get("status").asInt());
        assertTrue(line.get("error").asText().contains("no such sensor"), "the cause is in the log");
        assertEquals(200, call("GET", "/health", null).statusCode());
    }

    @Test
    void bugARefusedDatabaseChangeWasAppliedByHalf() throws Exception {
        assertEquals(400, call("POST", "/admin/db", "{\"down\":true,\"failureRate\":7}").statusCode());
        assertEquals(200, call("PUT", "/items/j", "{\"value\":\"x\"}").statusCode(), "the database is still up");
    }

    @Test
    void aPathWithALongRunOfSlashesIsAnsweredAtOnce() throws Exception {
        // Bug: the pattern "/+$" took time that grows with the square of the run, so this path kept
        // a request thread busy for about a minute. The client here waits 10 s.
        assertEquals(404, call("GET", "/x" + "/".repeat(150_000) + "y", null).statusCode());
        assertEquals(200, call("GET", "/policies///", null).statusCode(), "slashes at the end are still ignored");
    }

    /** Takes as long as the server gives a request to arrive (10 s); waits for the answer, not for a fixed time. */
    @Test
    void clientsThatNeverSendTheirBodyDoNotHoldEveryThreadForEver() throws Exception {
        List<Socket> stalled = new ArrayList<>();
        try {
            for (int i = 0; i < 16; i++) { // as many as the server has threads
                Socket s = new Socket("127.0.0.1", server.port());
                stalled.add(s);
                s.getOutputStream().write("PUT /items/a HTTP/1.1\r\nHost: x\r\nContent-Length: 50\r\n\r\n{"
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
