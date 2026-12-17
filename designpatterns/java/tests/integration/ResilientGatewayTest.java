package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import microservices.apigateway.ApiGateway;
import microservices.apigateway.GatewayRequest;
import microservices.apigateway.GatewayResponse;
import microservices.apigateway.Router;
import microservices.apigateway.ServiceHandler;
import microservices.circuitbreaker.CircuitBreaker;
import microservices.circuitbreaker.CircuitOpenException;
import microservices.circuitbreaker.CircuitState;
import microservices.retry.RetryConfig;
import microservices.retry.RetryExhaustedException;
import microservices.retry.RetryPolicy;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Gateway -&gt; retry -&gt; circuit breaker -&gt; flaky backend.
 *
 * <p>Retry is the outer layer: each attempt goes through the breaker. Once the breaker is open the
 * retry stops at once (an open circuit is not worth retrying) and the gateway answers 503.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class ResilientGatewayTest {

    private final AtomicLong clock = new AtomicLong();
    private final List<Long> sleeps = new ArrayList<>();
    private final AtomicBoolean backendHealthy = new AtomicBoolean(false);
    private final AtomicInteger backendCalls = new AtomicInteger();

    private final ServiceHandler flakyBackend = req -> {
        backendCalls.incrementAndGet();
        if (!backendHealthy.get()) {
            throw new IllegalStateException("inventory backend down");
        }
        return GatewayResponse.of(200, "stock ok");
    };

    private final CircuitBreaker breaker = new CircuitBreaker(3, 1000, clock::get);
    private final RetryPolicy retry = new RetryPolicy(new RetryConfig(2, 10, 2, 100), sleeps::add,
            d -> d, e -> !(e instanceof CircuitOpenException));

    /** The resilience stack as a handler decorator; maps failures to HTTP statuses. */
    private ServiceHandler resilient(ServiceHandler backend) {
        return req -> {
            try {
                return retry.execute(() -> breaker.call(() -> backend.handle(req)));
            } catch (CircuitOpenException e) {
                return GatewayResponse.of(503, "circuit open");
            } catch (RetryExhaustedException e) {
                return GatewayResponse.of(503, "backend unavailable");
            }
        };
    }

    @Test
    void breakerOpensThenRecoversAfterTheResetTimeout() {
        ApiGateway gateway = new ApiGateway(new Router().addRoute("/inventory", "inventory"))
                .register("inventory", resilient(flakyBackend));
        GatewayRequest request = GatewayRequest.get("/inventory/sku-1");

        // Request 1: two attempts, both fail -> 503 from exhausted retries; breaker counts 2 failures.
        assertEquals(503, gateway.handle(request).status());
        assertEquals(CircuitState.CLOSED, breaker.state());
        // Request 2: the first attempt is the 3rd consecutive failure and trips the breaker; the
        // retry's second attempt is rejected by the open breaker and not retried further.
        GatewayResponse tripped = gateway.handle(request);
        assertEquals(503, tripped.status());
        assertEquals("circuit open", tripped.body());
        assertEquals(CircuitState.OPEN, breaker.state());
        assertEquals(3, backendCalls.get());

        // While open, requests fail fast without touching the backend.
        clock.set(500);
        assertEquals(503, gateway.handle(request).status());
        assertEquals(3, backendCalls.get());

        // After the reset timeout the backend is healthy again: the half-open trial closes the breaker.
        backendHealthy.set(true);
        clock.set(1000);
        GatewayResponse recovered = gateway.handle(request);
        assertEquals(200, recovered.status());
        assertEquals("stock ok", recovered.body());
        assertEquals(CircuitState.CLOSED, breaker.state());
        // Requests 1 and 2 each waited once between their two attempts; open-circuit rejections never wait.
        assertEquals(List.of(10L, 10L), sleeps);
    }

    @Test
    void transientFailureIsHiddenByRetry() {
        AtomicInteger calls = new AtomicInteger();
        ServiceHandler failsOnce = req -> {
            if (calls.incrementAndGet() == 1) {
                throw new IllegalStateException("blip");
            }
            return GatewayResponse.of(200, "fine");
        };
        ApiGateway gateway = new ApiGateway(new Router().addRoute("/", "web")).register("web", resilient(failsOnce));
        assertEquals(200, gateway.handle(GatewayRequest.get("/")).status());
        assertEquals(CircuitState.CLOSED, breaker.state());
        assertEquals(0, breaker.consecutiveFailures());
    }
}
