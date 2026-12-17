package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import microservices.apigateway.GatewayResponse;
import microservices.bulkhead.Bulkhead;
import microservices.bulkhead.BulkheadRegistry;
import microservices.fallback.FallbackChain;
import microservices.fallback.FallbackResult;
import microservices.healthcheck.CheckResult;
import microservices.healthcheck.HealthChecker;
import microservices.healthcheck.HealthReport;
import microservices.healthcheck.HealthStatus;
import microservices.ratelimiter.RateLimitDecision;
import microservices.ratelimiter.RateLimiter;
import microservices.timeout.Deadline;
import microservices.timeout.ManualClock;
import microservices.timeout.SimulatedDownstream;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Rate limiter -&gt; bulkhead -&gt; timeout -&gt; fallback on one product-page request path, with a
 * health check that reports a saturated bulkhead as a non-critical DOWN component (DEGRADED).
 *
 * <p>The rate limiter answers 429 before any work is done; the catalog call runs in the
 * {@code catalog} bulkhead (two slots) and under the request deadline with a 300 ms per-call
 * timeout; a bulkhead rejection or a timeout is served by the fallback chain (last good page for
 * the product, else a generic page).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class ResilientRequestPathTest {

    private static final long REQUEST_BUDGET_MS = 1000;
    private static final long CATALOG_TIMEOUT_MS = 300;

    private final ManualClock clock = new ManualClock(0);
    private final List<String> backendCalls = new ArrayList<>();
    private long catalogLatency = 50;

    private final RateLimiter limiter = new RateLimiter(3, 1, clock);
    private final BulkheadRegistry bulkheads = new BulkheadRegistry();
    private final Bulkhead catalog = bulkheads.register("catalog", 2, 0);
    private final HealthChecker health = new HealthChecker(clock, 0);
    private Deadline deadline;

    private final FallbackChain<String> pages = new FallbackChain<>(product -> catalog.execute(() ->
            deadline.call(timeout -> {
                backendCalls.add(product);
                return new SimulatedDownstream<>(clock, catalogLatency, "page:" + product).call(timeout);
            }, CATALOG_TIMEOUT_MS)), () -> "page:generic");

    ResilientRequestPathTest() {
        health.register("catalog-bulkhead", false, () -> {
            String detail = catalog.activeCount() + "/" + catalog.maxConcurrent() + " active";
            return catalog.isSaturated() ? CheckResult.down("saturated: " + detail) : CheckResult.up(detail);
        });
    }

    private GatewayResponse handle(String apiKey, String product) {
        RateLimitDecision decision = limiter.tryAcquire(apiKey);
        if (!decision.allowed()) {
            return new GatewayResponse(429, Map.of("Retry-After-Ms", Long.toString(decision.retryAfterMillis())),
                    "rate limited");
        }
        deadline = new Deadline(clock, REQUEST_BUDGET_MS);
        FallbackResult<String> result = pages.get(product);
        return new GatewayResponse(200, Map.of("X-Source", result.source().value()), result.value());
    }

    @Test
    void healthyPathServesThePrimary() {
        GatewayResponse response = handle("key-a", "sku-1");
        assertEquals(200, response.status());
        assertEquals("page:sku-1", response.body());
        assertEquals("primary", response.headers().get("X-Source"));
        assertEquals(0, catalog.activeCount());
        assertEquals(HealthStatus.UP, health.readiness().status());
    }

    @Test
    void slowCatalogTimesOutAndTheLastGoodPageIsServed() {
        handle("key-a", "sku-1");
        catalogLatency = 5000;
        long started = clock.getAsLong();
        GatewayResponse response = handle("key-a", "sku-1");
        assertEquals("page:sku-1", response.body());
        assertEquals("cache", response.headers().get("X-Source"));
        assertEquals(CATALOG_TIMEOUT_MS, clock.getAsLong() - started);
        assertEquals("default", handle("key-a", "sku-2").headers().get("X-Source"));
    }

    @Test
    void saturatedBulkheadDegradesHealthAndFallsBack() {
        handle("key-a", "sku-1");
        catalog.acquire("in-flight-1");
        catalog.acquire("in-flight-2");
        HealthReport report = health.readiness();
        assertEquals(HealthStatus.DEGRADED, report.status());
        assertEquals(200, report.httpStatus());
        assertEquals("saturated: 2/2 active", report.components().get("catalog-bulkhead").details());

        int callsBefore = backendCalls.size();
        assertEquals("cache", handle("key-a", "sku-1").headers().get("X-Source"));
        assertEquals(callsBefore, backendCalls.size());
        assertEquals(1, catalog.rejectedCount());

        catalog.release("in-flight-1");
        assertEquals(HealthStatus.UP, health.readiness().status());
        assertEquals("primary", handle("key-a", "sku-1").headers().get("X-Source"));
    }

    @Test
    void rateLimitedClientGets429AndNeverReachesTheBulkhead() {
        for (int i = 0; i < 3; i++) {
            assertEquals(200, handle("key-a", "sku-1").status());
        }
        int callsBefore = backendCalls.size();
        clock.advance(1);
        GatewayResponse response = handle("key-a", "sku-1");
        assertEquals(429, response.status());
        // Three 50 ms backend calls plus 1 ms refilled 151 of the 1000 milli-tokens needed.
        assertEquals("849", response.headers().get("Retry-After-Ms"));
        assertEquals(callsBefore, backendCalls.size());
        assertEquals(200, handle("key-b", "sku-1").status());
    }
}
