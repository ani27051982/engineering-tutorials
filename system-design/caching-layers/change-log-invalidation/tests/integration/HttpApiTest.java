package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import integration.TestServer.Answer;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Every route over real HTTP, and the faults that can be switched on.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class HttpApiTest {

    private TestServer s;

    @BeforeEach
    void start() throws Exception {
        s = new TestServer();
    }

    @AfterEach
    void stop() {
        s.close();
    }

    @Test
    void aWriteIsReadBackFirstFromTheDatabaseThenFromTheCache() throws Exception {
        Answer w = s.put("a", "red", "shoes", "");
        assertEquals(200, w.status());
        assertEquals("[\"item:a\",\"category:shoes\"]", w.json().get("oldKeys").toString());
        assertEquals("database", s.get("/items/a").json().get("source").asText());
        Answer hit = s.get("/items/a");
        assertEquals("cache", hit.json().get("source").asText());
        assertEquals("red", hit.json().get("value").asText());
        assertEquals(w.json().get("version"), hit.json().get("version"));
        assertTrue(hit.json().get("node").asText().startsWith("cache-"));
        assertEquals("a=red", s.get("/categories/shoes").json().get("value").asText());
    }

    @Test
    void anItemCanMoveAndBeDeleted() throws Exception {
        s.put("a", "red", "shoes", "");
        s.put("b", "red", "shoes", "");
        s.get("/categories/shoes");
        s.put("a", "red", "bags", "");
        assertEquals("b=red", s.get("/categories/shoes").json().get("value").asText());
        assertEquals("a=red", s.get("/categories/bags").json().get("value").asText());
        s.call("PUT", "/items/a", "{\"value\":\"blue\"}");
        assertEquals("a=blue", s.get("/categories/bags").json().get("value").asText(), "the category was kept");
        assertEquals(200, s.call("DELETE", "/items/a", "").status());
        assertEquals(404, s.get("/items/a").status());
        assertEquals(404, s.get("/categories/bags").status());
        assertEquals("no item a", s.call("DELETE", "/items/a", "").json().get("error").asText());
    }

    @Test
    void withDeleteLogTheOldValueStaysUntilTheInvalidatorRuns() throws Exception {
        s.put("a", "red", "shoes", "");
        s.get("/items/a");
        s.put("a", "blue", "shoes", "?delete=log");
        assertEquals("red", s.get("/items/a").json().get("value").asText());
        assertEquals("[\"item:a\"]", s.get("/check").json().get("staleKeys").toString());
        assertEquals(2, s.metric("invalidator_log_lag_records"));
        assertTrue(s.metric("invalidator_log_lag_seconds") > 0);
        assertTrue(s.post("/admin/drain").json().get("settled").asBoolean());
        assertEquals("blue", s.get("/items/a").json().get("value").asText());
        assertEquals("[]", s.get("/check").json().get("staleKeys").toString());
        assertEquals(1, s.metric("catalog_stale_reads_total"));
        assertTrue(s.metric("catalog_longest_stale_seconds") > 0);
        assertEquals(0, s.metric("invalidator_log_lag_records"));
    }

    @Test
    void anAppThatDiesAfterTheCommitIsRepairedByTheLog() throws Exception {
        s.put("a", "red", "shoes", "");
        s.get("/items/a");
        assertEquals(2, s.post("/admin/app/crash-next-write").json().get("nextWriteDiesAtStep").asInt());
        Answer dead = s.put("a", "blue", "shoes", "");
        assertEquals(500, dead.status());
        assertEquals("crashed at COMMITTED", dead.json().get("error").asText());
        assertEquals("red", s.get("/items/a").json().get("value").asText());
        s.post("/admin/drain");
        assertEquals("blue", s.get("/items/a").json().get("value").asText());
        assertEquals(200, s.put("a", "green", "shoes", "").status(), "only one write dies");
    }

    @Test
    void theLagIsReportedWhileTheInvalidatorIsDown() throws Exception {
        s.post("/admin/invalidator/stop");
        s.put("a", "red", "shoes", "");
        assertEquals(0, s.metric("invalidator_up"));
        assertEquals(1, s.metric("invalidator_log_lag_records"), "nothing was ever saved: counted from the start");
        assertFalse(s.post("/admin/drain").json().get("settled").asBoolean());
        s.post("/admin/invalidator/start");
        assertTrue(s.post("/admin/drain").json().get("settled").asBoolean());
        s.post("/admin/invalidator/stop");
        s.put("a", "blue", "shoes", "");
        assertEquals(1, s.metric("invalidator_log_lag_records"), "counted from the saved position");
        assertFalse(s.get("/stats").json().at("/invalidator/running").asBoolean());
    }

    @Test
    void aNodeThatWasCutOffServesAgainAfterItsHints() throws Exception {
        String node = s.put("a", "red", "shoes", "").status() == 200 ? s.get("/items/a").json().get("node").asText() : "";
        s.post("/admin/drain");
        s.post("/admin/nodes/" + node + "/cut");
        assertEquals("database_node_away", s.get("/items/a").json().get("source").asText());
        s.put("a", "blue", "shoes", "");
        assertTrue(s.metric("app_deletes_failed_total") >= 1);
        s.post("/admin/drain");
        assertEquals(1, s.metric("invalidator_failed_packets_total"));
        assertTrue(s.get("/stats").json().at("/invalidator/hints").asInt() >= 1);
        s.post("/admin/nodes/" + node + "/heal");
        assertEquals("database_node_away", s.get("/items/a").json().get("source").asText(), "not open yet");
        assertEquals(0, s.metric("cache_node_open{node=\"" + node + "\"}"));
        s.post("/admin/drain");
        assertEquals(1, s.metric("cache_node_open{node=\"" + node + "\"}"));
        assertEquals("database", s.get("/items/a").json().get("source").asText());
        assertEquals("blue", s.get("/items/a").json().get("value").asText());
    }

    @Test
    void aRestartedNodeIsEmptyAndACutLogFlushesTheOthers() throws Exception {
        for (int i = 0; i < 30; i++) {
            s.put("p" + i, "v1", "shoes", "");
        }
        s.post("/admin/drain");
        for (int i = 0; i < 30; i++) {
            s.get("/items/p" + i);
        }
        assertEquals(30, s.get("/check").json().get("cachedKeys").asInt());
        s.post("/admin/nodes/cache-1/restart");
        assertEquals(0, s.get("/stats").json().at("/nodes/cache-1/entries").asInt());
        int left = s.get("/check").json().get("cachedKeys").asInt();
        assertTrue(left > 0 && left < 30);
        for (int i = 0; i < 30; i++) {
            s.put("p" + i, "v2", "shoes", "?delete=log");
        }
        assertEquals(left, s.get("/check").json().get("staleKeys").size());
        assertEquals(200, s.post("/admin/log/truncate").status());
        s.post("/admin/drain");
        assertEquals(0, s.get("/check").json().get("cachedKeys").asInt());
        assertEquals(2, s.metric("invalidator_log_truncations_total"));
        assertTrue(s.metric("invalidator_node_flushes_total") >= 3);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            GET    | /                               |                         | 404
            GET    | /nope                           |                         | 404
            GET    | /items                          |                         | 404
            GET    | /items/none                     |                         | 404
            GET    | /categories/none                |                         | 404
            POST   | /categories/x                   |                         | 404
            GET    | /items/bad!name                 |                         | 400
            GET    | /items/a?delete=never           |                         | 400
            PUT    | /items/a                        |                         | 400
            PUT    | /items/a                        | {"value":1}             | 400
            PUT    | /items/a                        | not json                | 400
            PUT    | /items/a                        | {"value":"v","category":"x y"} | 400
            PATCH  | /items/a                        |                         | 405
            POST   | /admin/nodes/cache-9/cut        |                         | 404
            POST   | /admin/nodes/cache-1/explode    |                         | 400
            POST   | /admin/nodes/cache-1            |                         | 404
            POST   | /admin/invalidator/start        | {"crashAtStep":-1}      | 400
            POST   | /admin/invalidator/start        | {"crashAtStep":"x"}     | 400
            POST   | /admin/invalidator/start        | {"crashAtStep":1000001} | 400
            """)
    void badRequestsGetAnErrorAndChangeNothing(String method, String path, String body, int status) throws Exception {
        Answer a = s.call(method, path, body == null ? "" : body);
        assertEquals(status, a.status(), a.raw().body());
        assertFalse(a.json().get("error").asText().isEmpty());
        assertEquals(0, s.metric("db_writes_total"));
        assertEquals(1, s.metric("invalidator_up"));
    }

    @Test
    void aBodyAboveTheLimitIsRefused() throws Exception {
        Answer a = s.call("PUT", "/items/a", "{\"value\":\"" + "x".repeat(17_000) + "\"}");
        assertEquals(400, a.status());
        assertEquals("the body is larger than 16 KiB", a.json().get("error").asText());
    }

    @Test
    void requestIdsAreEchoedOrMadeAndLogged() throws Exception {
        Answer own = s.call("GET", "/health", "", "X-Request-Id", "my-id.1");
        assertEquals("ok", own.json().get("status").asText());
        assertEquals("my-id.1", own.raw().headers().firstValue("X-Request-Id").orElseThrow());
        Answer made = s.call("GET", "/health", "", "X-Request-Id", "bad id!");
        assertTrue(made.raw().headers().firstValue("X-Request-Id").orElseThrow().matches("req-\\d+"));
        assertTrue(s.log.stream().anyMatch(l -> l.contains("\"requestId\":\"my-id.1\"") && l.contains("\"status\":200")));
        assertFalse(s.log.toString().contains("bad id!"));
    }

    @Test
    void metricsCountWhatHappened() throws Exception {
        s.put("a", "red", "shoes", "");
        s.get("/items/a");
        s.get("/items/a");
        s.post("/admin/drain");
        assertEquals(1, s.metric("catalog_reads_total{source=\"cache\"}"));
        assertEquals(1, s.metric("catalog_reads_total{source=\"database\"}"));
        assertEquals(2, s.metric("catalog_read_seconds_count"));
        assertEquals(2, s.metric("app_deletes_total"));
        assertEquals(2, s.metric("invalidator_deletes_total"));
        assertEquals(2, s.metric("invalidation_delay_seconds_count"));
        assertEquals(1, s.metric("cache_deletes_total{result=\"kept_newer\"}"), "item:a was filled after the change");
        assertEquals(3, s.metric("cache_deletes_total{result=\"not_cached\"}"));
        assertEquals(1, s.metric("db_reads_total"));
        assertEquals("text/plain; version=0.0.4; charset=utf-8",
                s.get("/metrics").raw().headers().firstValue("Content-Type").orElseThrow());
    }

    /** Takes as long as the server gives a request to arrive (10 s); waits for the answer, not for a fixed time. */
    @Test
    void clientsThatNeverSendTheirBodyDoNotHoldEveryThreadForEver() throws Exception {
        List<Socket> stalled = new ArrayList<>();
        try {
            for (int i = 0; i < 16; i++) { // as many as the server has threads
                Socket c = new Socket("127.0.0.1", s.port());
                stalled.add(c);
                c.getOutputStream().write("PUT /items/a HTTP/1.1\r\nHost: x\r\nContent-Length: 50\r\n\r\n{"
                        .getBytes(StandardCharsets.US_ASCII));
            }
            assertEquals(200, s.get("/health").status());
        } finally {
            for (Socket c : stalled) {
                c.close();
            }
        }
    }
}
