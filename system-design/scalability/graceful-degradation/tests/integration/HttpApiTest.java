package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.degradation.GracefulDegradationApplication;
import com.tutorials.degradation.http.Json;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

/**
 * The HTTP API on a free port, driven in real time. Each test uses its own SKUs and
 * undoes its faults, flags, routes and brownout pins afterwards.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class HttpApiTest {

    private GracefulDegradationApplication.Running app;
    private String base;
    private final List<String> logs = new CopyOnWriteArrayList<>();
    private final HttpClient http = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY)
            .connectTimeout(Duration.ofSeconds(5)).build();

    @BeforeAll
    void start() throws Exception {
        app = GracefulDegradationApplication.start(0, GracefulDegradationApplication.demoConfig(), logs::add);
        base = "http://127.0.0.1:" + app.server().port();
    }

    @AfterAll
    void stop() {
        app.stop();
    }

    @AfterEach
    void reset() throws Exception {
        call("DELETE", "/faults", null);
        call("DELETE", "/flags", null);
        call("DELETE", "/routes", null);
        for (String r : List.of("eu", "us", "ap")) {
            call("POST", "/brownout", "{\"region\":\"" + r + "\",\"level\":\"auto\"}");
        }
    }

    private HttpResponse<String> call(String method, String path, String body) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(15));
        b.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static Map<String, Object> json(HttpResponse<String> r) {
        return Json.parseObject(r.body());
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> comp(HttpResponse<String> r, String dep) {
        return (Map<String, Object>) ((Map<String, Object>) json(r).get("components")).get(dep);
    }

    @Test
    void healthAnswersAndUnknownRoutesAre404() throws Exception {
        assertEquals(200, call("GET", "/health", null).statusCode());
        assertEquals(404, call("GET", "/nope", null).statusCode());
        assertEquals(405, call("POST", "/products/sku-1", "{}").statusCode());
        assertEquals(400, call("GET", "/products/sku-1?region=mars", null).statusCode());
    }

    @Test
    void aHealthyPageRendersEveryComponentLive() throws Exception {
        HttpResponse<String> r = null;
        for (int i = 0; i < 5; i++) { // the first pages after start can be slow on a cold JVM
            r = call("GET", "/products/sku-10?region=us", null);
            if ("FULL".equals(json(r).get("status"))) {
                break;
            }
        }
        assertEquals(200, r.statusCode());
        assertEquals("FULL", json(r).get("status"), r.body());
        assertEquals("0", r.headers().firstValue("X-Degradation-Level").orElse(""));
        assertEquals("us", r.headers().firstValue("X-Served-By").orElse(""));
        assertTrue(r.headers().firstValue("X-Degraded").isEmpty());
        assertTrue(r.headers().firstValue("X-Request-Id").orElse("").startsWith("req-"));
        assertEquals("live", comp(r, "price").get("source"));
    }

    @Test
    void aHungOptionalDependencyDegradesThePageInsteadOfFailingIt() throws Exception {
        call("GET", "/products/sku-11?region=eu", null);
        assertEquals(201, call("POST", "/faults",
                "{\"dependency\":\"recommendations\",\"region\":\"eu\",\"mode\":\"hang\",\"seconds\":30}").statusCode());
        HttpResponse<String> r = call("GET", "/products/sku-11?region=eu", null);
        assertEquals(200, r.statusCode());
        assertEquals("DEGRADED", json(r).get("status"));
        assertTrue(r.headers().firstValue("X-Degraded").orElse("").contains("recommendations=static"));
        assertEquals("static", comp(r, "recommendations").get("source"));
        double latency = ((Number) json(r).get("latencyMs")).doubleValue();
        assertTrue(latency < 60, "the page kept its 60 ms budget: " + latency);
    }

    @Test
    void aFailingPriceServesTheCachedPriceMarkedStaleAndCheckoutRevalidates() throws Exception {
        call("POST", "/prices", "{\"sku\":\"sku-12\",\"priceMinor\":1999}");
        assertEquals(200, call("GET", "/products/sku-12?region=ap", null).statusCode());
        call("POST", "/faults", "{\"dependency\":\"price\",\"region\":\"ap\",\"mode\":\"errors\",\"seconds\":30}");
        call("POST", "/prices", "{\"sku\":\"sku-12\",\"priceMinor\":2499}");
        HttpResponse<String> r = call("GET", "/products/sku-12?region=ap", null);
        assertEquals("stale", comp(r, "price").get("source"));
        assertTrue(r.headers().firstValue("X-Degraded").orElse("").contains("price=stale-"));
        assertTrue(r.headers().firstValue("X-Stale-Max-Age").isPresent());
        HttpResponse<String> c = call("POST", "/checkout",
                "{\"region\":\"ap\",\"sku\":\"sku-12\",\"shownPriceMinor\":1999}");
        assertEquals(503, c.statusCode(), "the price cannot be confirmed, so nothing is charged");
        assertEquals("PRICE_UNAVAILABLE", json(c).get("result"));
        call("DELETE", "/faults", null);
        c = call("POST", "/checkout", "{\"region\":\"ap\",\"sku\":\"sku-12\",\"shownPriceMinor\":1999}");
        assertEquals(409, c.statusCode());
        assertEquals("PRICE_CHANGED", json(c).get("result"));
        assertEquals(2499L, json(c).get("livePriceMinor"));
        c = call("POST", "/checkout", "{\"region\":\"ap\",\"sku\":\"sku-12\",\"shownPriceMinor\":2499}");
        assertEquals(200, c.statusCode());
        assertEquals(2499L, json(c).get("chargedMinor"));
    }

    @Test
    void checkoutRefusesWhenStockRanOut() throws Exception {
        call("POST", "/stock", "{\"sku\":\"sku-13\",\"units\":1}");
        long price = ((Number) ((Map<?, ?>) comp(call("GET", "/products/sku-13?region=us", null), "price")
                .get("value")).get("amountMinor")).longValue();
        String body = "{\"region\":\"us\",\"sku\":\"sku-13\",\"shownPriceMinor\":" + price + "}";
        assertEquals(200, call("POST", "/checkout", body).statusCode());
        HttpResponse<String> second = call("POST", "/checkout", body);
        assertEquals(409, second.statusCode());
        assertEquals("OUT_OF_STOCK", json(second).get("result"));
    }

    @Test
    void theWritePathGoingDownPutsTheRegionInReadOnlyMode() throws Exception {
        call("POST", "/faults", "{\"dependency\":\"cart\",\"region\":\"us\",\"mode\":\"errors\",\"seconds\":30}");
        boolean readOnly = false;
        for (int i = 0; i < 40 && !readOnly; i++) { // the monitor probes once a second
            Thread.sleep(100);
            readOnly = call("GET", "/products/sku-14?region=us", null).headers().firstValue("X-Read-Only").isPresent();
        }
        assertTrue(readOnly, "read-only within a few probes");
        HttpResponse<String> c = call("POST", "/checkout", "{\"region\":\"us\",\"sku\":\"sku-14\",\"shownPriceMinor\":1}");
        assertEquals(503, c.statusCode());
        assertEquals("READ_ONLY", json(c).get("result"));
        assertTrue(logs.stream().anyMatch(l -> l.contains("write path down: read-only mode")));
    }

    @Test
    void aPinnedBrownoutLevelDropsWidgetsAndShowsInTheHeaders() throws Exception {
        HttpResponse<String> b = call("POST", "/brownout", "{\"region\":\"ap\",\"level\":2}");
        assertEquals(200, b.statusCode(), b.body());
        HttpResponse<String> r = call("GET", "/products/sku-15?region=ap", null);
        assertEquals("2", r.headers().firstValue("X-Degradation-Level").orElse(""));
        assertEquals("level_2", comp(r, "reviews").get("reason"));
        assertEquals("live", comp(r, "price").get("source"));
        assertEquals(400, call("POST", "/brownout", "{\"region\":\"ap\",\"level\":7}").statusCode());
        assertTrue(call("GET", "/brownout", null).body().contains("\"mode\":\"manual\""));
    }

    @Test
    void aKillSwitchTurnsOneWidgetOffInOneRegion() throws Exception {
        assertEquals(200, call("POST", "/flags",
                "{\"dependency\":\"ads\",\"region\":\"eu\",\"enabled\":false}").statusCode());
        assertEquals("kill_switch", comp(call("GET", "/products/sku-16?region=eu", null), "ads").get("reason"));
        assertFalse("kill_switch".equals(comp(call("GET", "/products/sku-16?region=us", null), "ads").get("reason")));
    }

    @Test
    void evacuatingARegionSendsItsUsersElsewhere() throws Exception {
        assertEquals(200, call("POST", "/routes", "{\"from\":\"ap\",\"to\":{\"us\":1.0}}").statusCode());
        HttpResponse<String> r = call("GET", "/products/sku-17?region=ap&user=u1", null);
        assertEquals("us", r.headers().firstValue("X-Served-By").orElse(""));
    }

    @Test
    void faultsAreValidated() throws Exception {
        assertEquals(400, call("POST", "/faults", "{\"dependency\":\"teleport\"}").statusCode());
        assertEquals(400, call("POST", "/faults", "{\"dependency\":\"price\",\"mode\":\"melt\"}").statusCode());
        assertEquals(400, call("POST", "/faults",
                "{\"dependency\":\"price\",\"mode\":\"errors\",\"errorRate\":2}").statusCode());
        assertEquals(400, call("POST", "/checkout", "{\"sku\":\"sku-1\"}").statusCode());
    }

    @Test
    void everyRequestIsLoggedAsJsonWithItsRequestIdAndLevel() throws Exception {
        HttpResponse<String> r = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).build().send(
                HttpRequest.newBuilder(URI.create(base + "/products/sku-18?region=eu"))
                        .header("X-Request-Id", "trace-abc").GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals("trace-abc", r.headers().firstValue("X-Request-Id").orElse(""));
        Thread.sleep(50);
        String line = logs.stream().filter(l -> l.contains("\"requestId\":\"trace-abc\"")).findFirst().orElseThrow();
        Map<String, Object> m = Json.parseObject(line);
        assertEquals("GET /products/{sku}", m.get("route"));
        assertTrue(m.containsKey("brownoutLevel"));
        assertTrue(m.containsKey("page"));
    }

    @Test
    void metricsExposeTheDegradationSignals() throws Exception {
        call("GET", "/products/sku-19?region=eu", null);
        HttpResponse<String> r = call("GET", "/metrics", null);
        assertEquals(200, r.statusCode());
        for (String name : List.of("page_requests_total", "page_dependency_calls_total", "page_components_total",
                "page_revenue_weighted_availability", "page_brownout_level", "page_breaker_state",
                "page_write_path_available", "page_latency_seconds_bucket", "checkout_total",
                "http_requests_total")) {
            assertTrue(r.body().contains(name), name);
        }
        assertTrue(call("GET", "/breakers", null).statusCode() == 200);
        assertTrue(call("GET", "/dependencies", null).body().contains("\"budgetMs\":60.0"));
    }
}
