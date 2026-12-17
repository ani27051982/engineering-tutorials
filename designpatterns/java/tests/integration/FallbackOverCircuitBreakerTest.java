package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import microservices.circuitbreaker.CircuitBreaker;
import microservices.circuitbreaker.CircuitOpenException;
import microservices.circuitbreaker.CircuitState;
import microservices.fallback.FallbackChain;
import microservices.fallback.FallbackResult;
import microservices.fallback.FallbackSource;
import microservices.healthcheck.CheckResult;
import microservices.healthcheck.HealthChecker;
import microservices.healthcheck.HealthStatus;
import microservices.retry.RetryConfig;
import microservices.retry.RetryPolicy;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Fallback chain over the existing retry and circuit breaker lessons, plus a health check.
 *
 * <p>The primary is retry -&gt; circuit breaker -&gt; recommendation engine. While the engine is
 * down the breaker opens; the fallback serves each user's last good list (or the default) without
 * touching the engine, and readiness reports the open breaker as DEGRADED. After the reset timeout
 * one successful trial closes the breaker again.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class FallbackOverCircuitBreakerTest {

    private final AtomicLong clock = new AtomicLong();
    private final AtomicBoolean engineHealthy = new AtomicBoolean(true);
    private final AtomicInteger engineCalls = new AtomicInteger();
    private final List<Long> sleeps = new ArrayList<>();

    private String recommend(String user) {
        int n = engineCalls.incrementAndGet();
        if (!engineHealthy.get()) {
            throw new IllegalStateException("engine unavailable");
        }
        return "recs-" + user + "-" + n;
    }

    @Test
    void openBreakerIsServedByTheFallbackAndReportedAsDegraded() {
        CircuitBreaker breaker = new CircuitBreaker(2, 1000, clock::get);
        // Retry real engine failures only: an open circuit is not worth retrying.
        RetryPolicy retry = new RetryPolicy(new RetryConfig(2, 10, 2, 10), sleeps::add, d -> d,
                e -> !(e instanceof CircuitOpenException));
        FallbackChain<String> chain = new FallbackChain<>(
                user -> retry.execute(() -> breaker.call(() -> recommend(user))), () -> "bestsellers");
        HealthChecker health = new HealthChecker(clock::get, 0);
        health.register("recommendations-breaker", false, () -> breaker.state() == CircuitState.OPEN
                ? CheckResult.down("circuit open") : CheckResult.up(""));

        FallbackResult<String> first = chain.get("u1");
        assertEquals(FallbackSource.PRIMARY, first.source());

        engineHealthy.set(false);
        assertEquals(first.value(), chain.get("u1").value());
        assertEquals(CircuitState.OPEN, breaker.state());
        assertEquals(HealthStatus.DEGRADED, health.readiness().status());

        int callsWhenOpen = engineCalls.get();
        assertEquals(FallbackSource.CACHE, chain.get("u1").source());
        assertEquals(FallbackSource.DEFAULT, chain.get("u2").source());
        assertEquals(callsWhenOpen, engineCalls.get());
        assertThrows(CircuitOpenException.class, () -> breaker.call(() -> recommend("probe")));

        engineHealthy.set(true);
        clock.addAndGet(1000);
        FallbackResult<String> fresh = chain.get("u1");
        assertEquals(FallbackSource.PRIMARY, fresh.source());
        assertNotEquals(first.value(), fresh.value());
        assertEquals(HealthStatus.UP, health.readiness().status());
        assertEquals(List.of(10L), sleeps);
    }
}
