package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tutorials.indexing.IndexingService;
import com.tutorials.indexing.http.IndexingHttpServer;
import com.tutorials.indexing.metrics.Metrics;
import com.tutorials.indexing.support.VirtualClock;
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
 * The HTTP API over a real socket (port 0). Background work is off and the sharded copy runs on
 * a virtual clock, so every test is deterministic; online builds are stepped by the test.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class HttpApiTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private IndexingService service;
    private IndexingHttpServer server;
    private final VirtualClock clock = new VirtualClock();
    private final List<String> log = new CopyOnWriteArrayList<>();
    private final HttpClient http = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY)
            .connectTimeout(Duration.ofSeconds(5)).build();
    private String base;

    @BeforeEach
    void start() throws Exception {
        Metrics metrics = new Metrics();
        service = new IndexingService(IndexingService.Config.forTests(), clock, metrics, log::add);
        server = new IndexingHttpServer(0, service, metrics, log::add);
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
    void healthAndUnknownRoutes() throws Exception {
        assertEquals(200, call("GET", "/health", null).statusCode());
        assertEquals(404, call("GET", "/nope", null).statusCode());
        assertEquals(405, call("PUT", "/orders/1", "{}").statusCode());
        assertEquals(404, call("GET", "/orders/999999", null).statusCode());
        assertEquals(400, call("GET", "/orders/abc", null).statusCode());
    }

    @Test
    void insertReadAndDeleteAnOrder() throws Exception {
        HttpResponse<String> created = call("POST", "/orders", "{\"userId\":77,\"status\":\"pending\",\"amount\":1234}");
        assertEquals(201, created.statusCode());
        JsonNode row = json(created);
        assertEquals(77, row.get("userId").asLong());
        assertEquals("pending", row.get("status").asText());
        assertEquals(3, row.get("indexEntriesWritten").asInt(), "primary key, user index, pending index");
        long id = row.get("id").asLong();
        assertEquals(1234, json(call("GET", "/orders/" + id, null)).get("amount").asLong());
        assertEquals(200, call("DELETE", "/orders/" + id, null).statusCode());
        assertEquals(404, call("GET", "/orders/" + id, null).statusCode());
        assertEquals(400, call("POST", "/orders", "{\"colour\":1}").statusCode());
        assertEquals(400, call("POST", "/orders", "{\"status\":\"lost\"}").statusCode());
    }

    @Test
    void queryShowsTheChosenPlanTheRejectedOnesAndTheRows() throws Exception {
        call("POST", "/orders", "{\"userId\":424242,\"amount\":5}");
        JsonNode r = json(call("GET", "/query?userId=424242&select=id,amount", null));
        assertEquals("IndexOnlyScan", r.at("/plan/plan").asText());
        assertEquals("orders_user_created", r.at("/plan/index").asText());
        assertEquals("SeqScan", r.at("/plan/rejected/0/plan").asText());
        assertEquals(1, r.at("/actual/rows").asInt());
        assertEquals(0, r.at("/actual/heapFetches").asInt());
        assertEquals(5, r.at("/rows/0/amount").asInt());
        JsonNode scan = json(call("GET", "/explain?status=paid", null));
        assertEquals("SeqScan", scan.at("/plan/plan").asText());
        assertTrue(scan.has("statistics"));
        JsonNode ssd = json(call("GET", "/explain?status=cancelled&randomPageCost=1.1", null));
        assertTrue(ssd.at("/plan/cost").asDouble() > 0);
        assertEquals(400, call("GET", "/query?amount=1..2&createdAt=1..2", null).statusCode());
        assertEquals(400, call("GET", "/query?limit=5000", null).statusCode());
    }

    @Test
    void onlineIndexBuildThenThePlannerUsesIt() throws Exception {
        HttpResponse<String> r = call("POST", "/indexes",
                "{\"name\":\"orders_seller_status\",\"columns\":[\"sellerId\",\"status\"],\"mode\":\"online\"}");
        assertEquals(202, r.statusCode());
        assertEquals("building", json(r).get("state").asText());
        assertEquals("SeqScan", json(call("GET", "/explain?sellerId=9&status=shipped", null)).at("/plan/plan").asText());
        for (int i = 0; i < 20; i++) {
            call("POST", "/orders", "{\"sellerId\":9,\"status\":\"shipped\"}");
            service.stepBuilds();
        }
        while (service.stepBuilds() > 0) {
            // finish
        }
        JsonNode idx = json(call("GET", "/indexes/orders_seller_status", null));
        assertEquals("ready", idx.get("state").asText());
        assertEquals(1.0, idx.at("/build/progress").asDouble());
        assertTrue(idx.at("/build/concurrentChangesApplied").asInt() >= 1);
        JsonNode plan = json(call("GET", "/explain?sellerId=9&status=shipped", null));
        assertEquals("orders_seller_status", plan.at("/plan/index").asText());
        assertEquals(409, call("POST", "/indexes",
                "{\"name\":\"orders_seller_status\",\"columns\":[\"amount\"],\"mode\":\"blocking\"}").statusCode());
    }

    @Test
    void blockingBuildPartialIndexRebuildDropAndAnalyze() throws Exception {
        HttpResponse<String> r = call("POST", "/indexes", "{\"name\":\"orders_big\",\"columns\":[\"amount\"],"
                + "\"include\":[\"userId\"],\"where\":{\"status\":\"cancelled\"},\"mode\":\"blocking\"}");
        assertEquals(201, r.statusCode());
        JsonNode idx = json(r);
        assertEquals("ready", idx.get("state").asText());
        assertEquals("cancelled", idx.at("/where/status").asText());
        assertTrue(idx.get("entries").asInt() < 200, "about 2% of 5,000 orders are cancelled");
        assertEquals(200, call("POST", "/indexes/orders_big/rebuild", null).statusCode());
        assertEquals(4, json(call("GET", "/indexes", null)).get("indexes").size());
        assertEquals(200, call("DELETE", "/indexes/orders_big", null).statusCode());
        assertEquals(404, call("GET", "/indexes/orders_big", null).statusCode());
        assertEquals(400, call("DELETE", "/indexes/orders_pkey", null).statusCode());
        assertEquals(400, call("POST", "/indexes", "{\"name\":\"x\",\"columns\":[\"nope\"]}").statusCode());
        assertEquals(400, call("POST", "/indexes", "{\"name\":\"x\",\"columns\":[\"amount\"],\"mode\":\"fast\"}")
                .statusCode());
        assertEquals(true, json(call("POST", "/analyze", null)).get("analyzed").asBoolean());
    }

    @Test
    void shardedLocalAndGlobalIndexesAndTheAsyncLag() throws Exception {
        JsonNode w = json(call("POST", "/sharded/orders", "{\"userId\":999001,\"amount\":250}"));
        assertEquals(1, w.get("shardsWrittenLocal").asInt());
        assertTrue(w.get("shardsWrittenGlobalSync").asInt() >= 1);
        JsonNode local = json(call("GET", "/sharded/orders?userId=999001&index=local", null));
        assertEquals(16, local.get("shardsTouched").asInt());
        assertEquals(1, local.get("count").asInt());
        JsonNode sync = json(call("GET", "/sharded/orders?userId=999001&index=global-sync&covering=true", null));
        assertEquals(1, sync.get("shardsTouched").asInt());
        assertEquals(1, sync.get("count").asInt());
        JsonNode async = json(call("GET", "/sharded/orders?userId=999001&index=global&covering=true", null));
        assertEquals(0, async.get("count").asInt(), "the async index has not applied the write yet");
        assertEquals("eventual (async index)", async.get("consistency").asText());
        clock.advance(20_000);
        assertEquals(1, json(call("GET", "/sharded/orders?userId=999001&index=global", null)).get("count").asInt());
        assertEquals(400, call("GET", "/sharded/orders?userId=1&index=other", null).statusCode());
        assertEquals(400, call("GET", "/sharded/orders", null).statusCode());
    }

    @Test
    void requestIdsAreEchoedAndLoggedAndMetricsCountRequests() throws Exception {
        HttpResponse<String> r = call("GET", "/query?userId=5", null, "trace-abc");
        assertEquals("trace-abc", r.headers().firstValue("X-Request-Id").orElseThrow());
        assertTrue(log.stream().anyMatch(l -> l.contains("\"requestId\":\"trace-abc\"") && l.contains("\"plan\":")));
        String generated = call("GET", "/health", null, "bad id!").headers().firstValue("X-Request-Id").orElseThrow();
        assertTrue(generated.startsWith("req-"));
        call("POST", "/orders", "{}");
        call("POST", "/orders", "{}");
        String metrics = call("GET", "/metrics", null).body();
        assertTrue(metrics.contains("indexing_http_requests_total{route=\"orders_insert\",code=\"2xx\"} 2\n"), metrics);
        assertTrue(metrics.contains("indexing_query_plans_total{plan=\"IndexScan\"} 1\n"), metrics);
        assertTrue(metrics.contains("indexing_index_build_progress{index=\"orders_user_created\"} 1\n"), metrics);
        assertTrue(metrics.contains("indexing_table_rows 5002\n"), metrics);
        assertTrue(metrics.contains("indexing_http_request_latency_seconds_count{route=\"query\"} 1\n"), metrics);
    }
}
