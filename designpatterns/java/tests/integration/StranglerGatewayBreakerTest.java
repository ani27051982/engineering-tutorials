package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import microservices.apigateway.ApiGateway;
import microservices.apigateway.GatewayRequest;
import microservices.apigateway.GatewayResponse;
import microservices.apigateway.Router;
import microservices.circuitbreaker.CircuitBreaker;
import microservices.circuitbreaker.CircuitOpenException;
import microservices.circuitbreaker.CircuitState;
import microservices.stranglerfig.StranglerRouter;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * API gateway -&gt; strangler router -&gt; circuit breaker -&gt; new service.
 *
 * <p>When the new service fails, the breaker opens and the migrated route fails fast with 503;
 * the operator rolls the route back to legacy (200 again). Once the new service is healthy the
 * route is migrated again and a half-open trial closes the breaker.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class StranglerGatewayBreakerTest {

    @Test
    void breakerTripsAndTheRouteIsRolledBackToLegacy() {
        AtomicLong clock = new AtomicLong();
        AtomicBoolean healthy = new AtomicBoolean(true);
        AtomicInteger calls = new AtomicInteger();
        CircuitBreaker breaker = new CircuitBreaker(2, 1000, clock::get);
        StranglerRouter router = new StranglerRouter(r -> GatewayResponse.of(200, "legacy " + r.path()), r -> {
            try {
                return breaker.call(() -> {
                    calls.incrementAndGet();
                    if (!healthy.get()) {
                        throw new IllegalStateException("orders-v2 unreachable");
                    }
                    return GatewayResponse.of(200, "new " + r.path());
                });
            } catch (CircuitOpenException e) {
                return GatewayResponse.of(503, "orders-v2 circuit open"); // fail fast
            }
        });
        ApiGateway gateway = new ApiGateway(new Router().addRoute("/", "shop")).register("shop", router);
        router.migrate("/orders");

        assertEquals("new /orders/1", gateway.handle(GatewayRequest.get("/orders/1")).body());

        healthy.set(false);
        assertEquals(502, gateway.handle(GatewayRequest.get("/orders/1")).status());
        assertEquals(502, gateway.handle(GatewayRequest.get("/orders/1")).status());
        assertEquals(CircuitState.OPEN, breaker.state());
        int before = calls.get();
        assertEquals(503, gateway.handle(GatewayRequest.get("/orders/1")).status());
        assertEquals(before, calls.get());

        router.rollback("/orders");
        GatewayResponse response = gateway.handle(GatewayRequest.get("/orders/1"));
        assertEquals(200, response.status());
        assertEquals("legacy /orders/1", response.body());
        assertTrue(response.headers().get(ApiGateway.REQUEST_ID_HEADER).startsWith("req-"));

        healthy.set(true);
        clock.addAndGet(1000);
        router.migrate("/orders");
        assertEquals("new /orders/1", gateway.handle(GatewayRequest.get("/orders/1")).body());
        assertEquals(CircuitState.CLOSED, breaker.state());
    }
}
