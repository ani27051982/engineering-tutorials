package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import microservices.bulkhead.Admission;
import microservices.bulkhead.Bulkhead;
import microservices.bulkhead.BulkheadFullException;
import microservices.fallback.FallbackChain;
import microservices.fallback.FallbackSource;
import microservices.healthcheck.CheckResult;
import microservices.healthcheck.HealthChecker;
import microservices.healthcheck.HealthStatus;
import microservices.ratelimiter.RateLimiter;
import microservices.timeout.CallTimeoutException;
import microservices.timeout.Deadline;
import microservices.timeout.DeadlineExceededException;
import microservices.timeout.ManualClock;
import microservices.timeout.SimulatedDownstream;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Named regressions for bulkhead, ratelimiter, timeout, fallback and
 * healthcheck: each name is the bug.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class ResilienceNamedBugRegressionTest {

    @Test
    void bulkheadReleaseMustHandTheSlotToTheOldestQueuedCallNotTheNewest() {
        Bulkhead b = new Bulkhead("payments", 1, 3);
        b.acquire("first");
        b.acquire("second");
        b.acquire("third");
        assertEquals(Optional.of("second"), b.release("first"));
        assertEquals(Optional.of("third"), b.release("second"));
    }

    @Test
    void bulkheadExecuteMustReleaseItsSlotWhenTheCallFails() {
        Bulkhead b = new Bulkhead("payments", 1, 0);
        for (int i = 0; i < 3; i++) {
            assertThrows(IllegalStateException.class, () -> b.execute(() -> {
                throw new IllegalStateException("payments down");
            }));
        }
        assertEquals("still usable", b.execute(() -> "still usable"));
    }

    @Test
    void bulkheadExecuteMustNotOvertakeQueuedCalls() {
        Bulkhead b = new Bulkhead("payments", 1, 1);
        b.acquire("slow");
        assertEquals(Admission.QUEUED, b.acquire("waiting"));
        assertThrows(BulkheadFullException.class, () -> b.execute(() -> "jump the queue"));
        assertEquals(Optional.of("waiting"), b.release("slow"));
    }

    @Test
    void rateLimiterMustNotLoseFractionalRefillBetweenRequests() {
        AtomicLong clock = new AtomicLong();
        RateLimiter limiter = new RateLimiter(1, 1, clock::get);
        limiter.tryAcquire("k");
        clock.set(600);
        assertFalse(limiter.tryAcquire("k").allowed());
        clock.set(1000);
        assertTrue(limiter.tryAcquire("k").allowed());
    }

    @Test
    void rateLimiterRetryAfterMustRoundUp() {
        AtomicLong clock = new AtomicLong();
        RateLimiter limiter = new RateLimiter(1, 3, clock::get);
        limiter.tryAcquire("k");
        clock.addAndGet(limiter.tryAcquire("k").retryAfterMillis());
        assertTrue(limiter.tryAcquire("k").allowed());
    }

    @Test
    void rateLimiterClockGoingBackwardsMustNotDrainOrDoubleRefill() {
        AtomicLong clock = new AtomicLong(10_000);
        RateLimiter limiter = new RateLimiter(2, 1, clock::get);
        limiter.tryAcquire("k");
        limiter.tryAcquire("k");
        clock.set(5_000);
        assertEquals(1000, limiter.tryAcquire("k").retryAfterMillis());
        clock.set(10_500);
        assertFalse(limiter.tryAcquire("k").allowed());
    }

    @Test
    void rateLimiterRefillMustNotOverflowAfterALongIdlePeriod() {
        AtomicLong clock = new AtomicLong();
        RateLimiter limiter = new RateLimiter(3, Long.MAX_VALUE / 1000, clock::get);
        limiter.tryAcquire("k");
        clock.set(Long.MAX_VALUE / 4);
        assertEquals(2, limiter.tryAcquire("k").remaining());
    }

    @Test
    void timeoutDeadlineMustPassDownTheRemainingBudgetNotTheFullBudget() {
        ManualClock clock = new ManualClock(0);
        Deadline deadline = new Deadline(clock, 1000);
        deadline.call(new SimulatedDownstream<>(clock, 700, "a"));
        assertThrows(CallTimeoutException.class, () -> deadline.call(new SimulatedDownstream<>(clock, 700, "b")));
        assertEquals(1000, clock.getAsLong());
        assertThrows(DeadlineExceededException.class, () -> deadline.call(new SimulatedDownstream<>(clock, 1, "c")));
    }

    @Test
    void fallbackMustNotCacheTheDefaultValue() {
        AtomicBoolean healthy = new AtomicBoolean(false);
        FallbackChain<String> chain = new FallbackChain<>(user -> {
            if (!healthy.get()) {
                throw new IllegalStateException("down");
            }
            return "recs-" + user;
        }, () -> "bestsellers");
        assertEquals(FallbackSource.DEFAULT, chain.get("u1").source());
        healthy.set(true);
        chain.get("u1");
        healthy.set(false);
        assertEquals(FallbackSource.CACHE, chain.get("u1").source());
    }

    @Test
    void healthCheckLivenessMustNotDependOnDependencies() {
        HealthChecker health = new HealthChecker(() -> 0, 0);
        health.register("database", true, () -> CheckResult.down("connection refused"));
        assertEquals(503, health.readiness().httpStatus());
        assertEquals(200, health.liveness().httpStatus());
    }

    @Test
    void healthCheckCacheMustExpireAtExactlyTheTtl() {
        AtomicLong clock = new AtomicLong();
        Iterator<CheckResult> answers = List.of(CheckResult.up(""), CheckResult.down("x")).iterator();
        HealthChecker health = new HealthChecker(clock::get, 100);
        health.register("database", true, answers::next);
        health.readiness();
        clock.set(100);
        assertEquals(HealthStatus.DOWN, health.readiness().status());
    }

    @Test
    void livenessAnswersWhileAReadinessCheckHangs() {
        // Bug: both probes shared one lock, so a hanging database check failed the liveness probe
        // too and the orchestrator restarted an instance whose only fault was its database.
        HealthChecker health = new HealthChecker(() -> 0, 0);
        List<Object> livenessDuringTheCheck = new ArrayList<>();
        health.register("database", true, () -> {
            try { // the "hanging" check ends only once liveness has answered, or after 5 s
                livenessDuringTheCheck.add(CompletableFuture.supplyAsync(health::liveness)
                        .get(5, TimeUnit.SECONDS).httpStatus());
            } catch (Exception e) {
                livenessDuringTheCheck.add(e.toString());
            }
            return CheckResult.up("");
        });
        health.readiness();
        assertEquals(List.of(200), livenessDuringTheCheck);
    }

    @Test
    void rateLimiterRejectsLimitsItCannotCount() {
        // Bug: capacity * 1000 overflowed for a huge "unlimited" capacity: every request was rejected.
        assertThrows(IllegalArgumentException.class, () -> new RateLimiter(Long.MAX_VALUE, 1, () -> 0));
        RateLimiter limiter = new RateLimiter(1, 1, () -> 0);
        assertThrows(IllegalArgumentException.class, () -> limiter.setOverride("k", 1, Long.MAX_VALUE));
        limiter.setOverride("k", RateLimiter.MAX_LIMIT, RateLimiter.MAX_LIMIT);
        assertEquals(RateLimiter.MAX_LIMIT - 1, limiter.tryAcquire("k").remaining());
    }
}
