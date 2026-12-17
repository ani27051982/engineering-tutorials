package unit.microservices.healthcheck;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import microservices.healthcheck.CheckResult;
import microservices.healthcheck.ComponentHealth;
import microservices.healthcheck.HealthChecker;
import microservices.healthcheck.HealthReport;
import microservices.healthcheck.HealthStatus;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for HealthChecker.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class HealthCheckerTest {

    /** A check whose answer the test sets; counts how often it ran. */
    private static final class Switch implements Supplier<CheckResult> {
        CheckResult result = CheckResult.up("ok");
        final AtomicInteger runs = new AtomicInteger();

        @Override
        public CheckResult get() {
            runs.incrementAndGet();
            return result;
        }
    }

    private final AtomicLong clock = new AtomicLong();
    private final Switch db = new Switch();
    private final Switch recs = new Switch();

    private HealthChecker checker(long ttl) {
        HealthChecker health = new HealthChecker(clock::get, ttl);
        health.register("database", true, db);
        health.register("recommendations", false, recs);
        return health;
    }

    @Test
    void allUp() {
        HealthReport report = checker(0).readiness();
        assertEquals(HealthStatus.UP, report.status());
        assertEquals(200, report.httpStatus());
        assertEquals(new ComponentHealth("database", HealthStatus.UP, true, "ok"), report.components().get("database"));
    }

    @Test
    void nonCriticalDownIsDegradedButStill200() {
        recs.result = CheckResult.down("engine timeout");
        HealthReport report = checker(0).readiness();
        assertEquals(HealthStatus.DEGRADED, report.status());
        assertEquals(200, report.httpStatus());
        assertEquals("engine timeout", report.components().get("recommendations").details());
    }

    @Test
    void criticalDownIs503ButLivenessStays200() {
        db.result = CheckResult.down("connection refused");
        HealthChecker health = checker(0);
        assertEquals(503, health.readiness().httpStatus());
        assertEquals(new HealthReport(HealthStatus.UP, 200, Map.of()), health.liveness());
        assertEquals(1, db.runs.get());
    }

    @Test
    void resultsAreCachedForTheTtl() {
        HealthChecker health = checker(1000);
        health.readiness();
        db.result = CheckResult.down("gone");
        clock.set(999);
        assertEquals(HealthStatus.UP, health.readiness().status());
        clock.set(1000);
        assertEquals(HealthStatus.DOWN, health.readiness().status());
        assertEquals(2, db.runs.get());
    }

    @Test
    void throwingCheckIsDownWithItsMessage() {
        HealthChecker health = new HealthChecker(clock::get, 0);
        health.register("database", true, () -> {
            throw new IllegalStateException("pool exhausted");
        });
        HealthReport report = health.readiness();
        assertEquals(HealthStatus.DOWN, report.status());
        assertTrue(report.components().get("database").details().contains("pool exhausted"));
    }

    @Test
    void brokenProcessFailsLiveness() {
        AtomicBoolean alive = new AtomicBoolean(true);
        HealthChecker health = new HealthChecker(clock::get, 0,
                () -> alive.get() ? CheckResult.up("") : CheckResult.down("deadlock"));
        assertEquals(200, health.liveness().httpStatus());
        alive.set(false);
        assertEquals(new HealthReport(HealthStatus.DOWN, 503, Map.of()), health.liveness());
    }

    @Test
    void noComponentsIsUp() {
        assertEquals(new HealthReport(HealthStatus.UP, 200, Map.of()), new HealthChecker(clock::get, 0).readiness());
    }

    @Test
    void registrationErrors() {
        HealthChecker health = checker(0);
        assertThrows(IllegalArgumentException.class, () -> health.register("database", false, db));
        assertThrows(IllegalArgumentException.class, () -> health.register("", false, db));
        assertThrows(IllegalArgumentException.class, () -> new HealthChecker(clock::get, -1));
    }
}
