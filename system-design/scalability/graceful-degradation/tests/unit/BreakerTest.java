package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.degradation.core.Breaker;
import com.tutorials.degradation.core.BreakerRegistry;
import com.tutorials.degradation.core.Config;
import com.tutorials.degradation.core.Granularity;
import com.tutorials.degradation.model.Dependency;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The circuit breaker: time-bucketed failure rate, minimum calls, open period, half-open
 * probes, and the key that decides its scope.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class BreakerTest {

    private final Config cfg = Config.defaults();

    private static void calls(Breaker b, long at, int ok, int failed) {
        for (int i = 0; i < ok; i++) {
            assertTrue(b.allow(at));
            b.record(at, true);
        }
        for (int i = 0; i < failed; i++) {
            assertTrue(b.allow(at));
            b.record(at, false);
        }
    }

    @Test
    void staysClosedBelowTheMinimumNumberOfCalls() {
        Breaker b = new Breaker("x", cfg, null);
        calls(b, 0, 0, cfg.breakerMinCalls - 1);
        assertEquals(Breaker.State.CLOSED, b.state());
    }

    @Test
    void opensAtTheFailureRateAndRefusesForTheOpenPeriod() {
        List<String> seen = new ArrayList<>();
        Breaker b = new Breaker("x", cfg, (key, from, to, now) -> seen.add(from + ">" + to));
        calls(b, 0, 10, 9);
        assertEquals(Breaker.State.CLOSED, b.state(), "19 calls is below the minimum of 20");
        calls(b, 0, 0, 1);
        assertEquals(Breaker.State.OPEN, b.state());
        assertFalse(b.allow(cfg.breakerOpenMicros - 1));
        assertEquals(1, b.refused());
        assertEquals(1, b.opens());
        assertEquals(List.of("CLOSED>OPEN"), seen);
    }

    @Test
    void oldBucketsAgeOutOfTheWindow() {
        Breaker b = new Breaker("x", cfg, null);
        calls(b, 0, 0, 15);
        long later = cfg.breakerBuckets * cfg.breakerBucketMicros + 1;
        calls(b, later, 10, 5);
        assertEquals(Breaker.State.CLOSED, b.state(), "the 15 old failures no longer count");
    }

    @Test
    void halfOpenLetsALimitedNumberOfProbesAndClosesWhenTheySucceed() {
        Breaker b = new Breaker("x", cfg, null);
        calls(b, 0, 0, cfg.breakerMinCalls);
        long t = cfg.breakerOpenMicros;
        for (int i = 0; i < cfg.breakerProbes; i++) {
            assertTrue(b.allow(t));
        }
        assertEquals(Breaker.State.HALF_OPEN, b.state());
        assertFalse(b.allow(t), "no more than " + cfg.breakerProbes + " probes at once");
        for (int i = 0; i < cfg.breakerProbes; i++) {
            b.record(t, true);
        }
        assertEquals(Breaker.State.CLOSED, b.state());
    }

    @Test
    void aFailedProbeOpensItAgain() {
        Breaker b = new Breaker("x", cfg, null);
        calls(b, 0, 0, cfg.breakerMinCalls);
        long t = cfg.breakerOpenMicros;
        assertTrue(b.allow(t));
        b.record(t, false);
        assertEquals(Breaker.State.OPEN, b.state());
        assertEquals(2, b.opens());
        assertFalse(b.allow(t + 1));
    }

    @Test
    void theKeyDecidesTheBlastRadius() {
        Config c = cfg.copy();
        c.breakerGranularity = Granularity.GLOBAL;
        assertEquals("catalogue", new BreakerRegistry(c, null).key(Dependency.CATALOGUE, "ap", 2));
        c.breakerGranularity = Granularity.REGION;
        assertEquals("catalogue@ap", new BreakerRegistry(c, null).key(Dependency.CATALOGUE, "ap", 2));
        c.breakerGranularity = Granularity.SHARD;
        BreakerRegistry r = new BreakerRegistry(c, null);
        assertEquals("catalogue@ap/2", r.key(Dependency.CATALOGUE, "ap", 2));
        assertEquals("reviews@ap", r.key(Dependency.REVIEWS, "ap", 2), "reviews are not sharded");
        assertTrue(r.get("a") == r.get("a"));
        assertEquals(1, r.all().size());
    }
}
