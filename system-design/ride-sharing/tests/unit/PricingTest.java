package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tutorials.ridesharing.dispatch.EtaEstimator;
import com.tutorials.ridesharing.geo.GeoPoint;
import com.tutorials.ridesharing.pricing.FareCalculator;
import com.tutorials.ridesharing.pricing.FareQuote;
import com.tutorials.ridesharing.pricing.FareSchedule;
import com.tutorials.ridesharing.pricing.SurgePricer;
import com.tutorials.ridesharing.support.ManualClock;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Example 5: surge multiplier, demand window and the upfront fare; plus the ETA
 * model.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class PricingTest {

    @Test
    void multiplierFollowsTheFormula() {
        assertEquals(100, SurgePricer.multiplierPercent(0, 0, 300));
        assertEquals(100, SurgePricer.multiplierPercent(3, 5, 300), "more cars than requests");
        assertEquals(100, SurgePricer.multiplierPercent(5, 5, 300));
        assertEquals(120, SurgePricer.multiplierPercent(6, 4, 300), "ratio 150 -> 125 -> step 120");
        assertEquals(200, SurgePricer.multiplierPercent(12, 4, 300), "3x demand -> 2.0x");
        assertEquals(300, SurgePricer.multiplierPercent(50, 2, 300), "capped");
        assertEquals(300, SurgePricer.multiplierPercent(1, 0, 300), "no supply -> cap, not division by zero");
        assertThrows(IllegalArgumentException.class, () -> SurgePricer.multiplierPercent(-1, 1, 300));
    }

    @Test
    void demandIsASlidingWindowOnTheClock() {
        ManualClock clock = new ManualClock(Instant.parse("2026-05-01T08:00:00Z"));
        SurgePricer pricer = new SurgePricer(clock, Duration.ofMinutes(5), 300);
        pricer.recordRequest("u33dc");
        clock.advance(Duration.ofMinutes(3));
        pricer.recordRequest("u33dc");
        pricer.recordRequest("u33dc");
        assertEquals(3, pricer.demand("u33dc"));
        clock.advance(Duration.ofMinutes(2));
        assertEquals(2, pricer.demand("u33dc"), "the first request is exactly 5 minutes old: out");
        clock.advance(Duration.ofMinutes(3));
        assertEquals(0, pricer.demand("u33dc"));
        assertEquals(0, pricer.demand("u33dd"));
        assertEquals(100, pricer.snapshot("u33dc", 0).surgePercent(), "no demand left, no surge");
        assertThrows(IllegalArgumentException.class, () -> new SurgePricer(clock, Duration.ZERO, 300));
        assertThrows(IllegalArgumentException.class, () -> new SurgePricer(clock, Duration.ofMinutes(1), 90));
    }

    @Test
    void etaUsesTheDetourFactorAndRoundsUp() {
        assertEquals(1_400, EtaEstimator.CITY.roadMetres(1_000));
        assertEquals(168, EtaEstimator.CITY.seconds(1_400), "1.4 km at 30 km/h");
        assertEquals(1, EtaEstimator.CITY.etaSeconds(1), "never 0 for a driver who is not here");
        assertEquals(0, EtaEstimator.CITY.etaSeconds(0));
        assertThrows(IllegalArgumentException.class, () -> new EtaEstimator(90, 30_000));
        assertThrows(IllegalArgumentException.class, () -> new EtaEstimator(140, 0));
    }

    @Test
    void fareAddsTheRateCardPartsThenAppliesSurgeAndTheMinimum() {
        FareCalculator calc = new FareCalculator(FareSchedule.CITY, EtaEstimator.CITY);
        GeoPoint a = new GeoPoint(52.52, 13.405);
        GeoPoint b = new GeoPoint(52.57, 13.405); // 5,559 m straight
        FareQuote q = calc.quote(a, b, "u33dc", 100);
        assertEquals(5_559, q.straightMetres());
        assertEquals(7_782, q.roadMetres());
        assertEquals(934, q.durationSeconds());
        assertEquals(933, q.distanceCents(), "7.782 km x 1.20");
        assertEquals(467, q.timeCents(), "934 s = 15.57 min x 0.30");
        assertEquals(1_650, q.totalCents());
        assertEquals(2_475, calc.quote(a, b, "u33dc", 150).totalCents(), "x1.5");
        assertEquals(700, calc.quote(a, new GeoPoint(52.521, 13.405), "u33dc", 100).totalCents(), "minimum fare");
        assertThrows(IllegalArgumentException.class, () -> calc.quote(a, b, "u33dc", 99));
        assertThrows(IllegalArgumentException.class, () -> new FareSchedule(-1, 0, 0, 0));
    }
}
