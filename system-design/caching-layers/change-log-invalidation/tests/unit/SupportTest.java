package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.changelog.app.WriteStep;
import com.tutorials.changelog.support.CrashPlan;
import com.tutorials.changelog.support.Hashing;
import com.tutorials.changelog.support.Latency;
import com.tutorials.changelog.support.Pause;
import com.tutorials.changelog.support.SimulatedCrash;
import com.tutorials.changelog.support.TimeSource;
import com.tutorials.changelog.support.VirtualClock;
import com.tutorials.changelog.support.Zipf;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Clocks, latencies, hashing, popularity and planned crashes.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class SupportTest {

    @Test
    void theVirtualClockMovesOnlyForward() {
        VirtualClock clock = new VirtualClock();
        clock.advance(5);
        clock.set(1_000_010);
        assertEquals(1_000_010, clock.micros());
        assertThrows(IllegalArgumentException.class, () -> clock.set(1_000_009));
        assertThrows(IllegalArgumentException.class, () -> clock.advance(-1));
        assertEquals(1_000_010, clock.micros(), "a refused move changes nothing");
    }

    @Test
    void theRealPauseTakesAtLeastTheTimeOnTheRealClockMostOfTheTime() {
        TimeSource clock = TimeSource.system();
        long before = clock.micros();
        assertTrue(before >= 1_000_000, "0 stays free for 'never'");
        // parkNanos may wake early without a reason, so wait several times.
        for (int i = 0; i < 20; i++) {
            Pause.real().micros(500);
        }
        assertTrue(clock.micros() - before >= 1_000);
    }

    @Test
    void latencyStaysInItsSpreadAndHasASlowTail() {
        Latency l = Latency.standard();
        Random random = new Random(3);
        int slow = 0;
        for (int i = 0; i < 10_000; i++) {
            long t = l.sample(l.readMicros(), random);
            boolean normal = t >= 1_500 && t <= 2_500;
            assertTrue(normal || t >= 15_000 && t <= 25_000, "sample " + t);
            slow += normal ? 0 : 1;
        }
        assertTrue(slow > 120 && slow < 280, "about 2% are slow: " + slow);
        assertEquals(4_000, Latency.fixed().sample(4_000, random));
        assertEquals(0, Latency.none().sample(Latency.none().readMicros(), random));
    }

    @Test
    void hashingIsStableAndSpreadsNeighbours() {
        assertEquals(Hashing.position("item:p1"), Hashing.position("item:p1"));
        assertNotEquals(Hashing.position("item:p1") >>> 48, Hashing.position("item:p2") >>> 48);
        int[] perBucket = new int[4];
        for (int i = 0; i < 4_000; i++) {
            perBucket[Hashing.bucket("p" + i, 4)]++;
        }
        for (int n : perBucket) {
            assertTrue(n > 850 && n < 1_150, "uneven buckets: " + n);
        }
    }

    @Test
    void zipfPrefersLowRanksAndStaysInRange() {
        Zipf zipf = new Zipf(100, 1.0, new Random(1));
        int[] seen = new int[101];
        for (int i = 0; i < 20_000; i++) {
            seen[zipf.next()]++;
        }
        assertEquals(0, seen[0]);
        assertTrue(seen[1] > 3_400 && seen[1] < 4_300, "rank 1 has about 1/5.19 of the draws: " + seen[1]);
        assertTrue(seen[1] > seen[2] && seen[2] > seen[10] && seen[10] > seen[100]);
    }

    @Test
    void aCrashPlanDiesAtItsStepAndKeepsTheTrace() {
        CrashPlan plan = CrashPlan.atStep(2);
        plan.reached(WriteStep.REQUEST_RECEIVED);
        SimulatedCrash crash = assertThrows(SimulatedCrash.class, () -> plan.reached(WriteStep.COMMITTED));
        assertEquals("crashed at COMMITTED", crash.getMessage());
        assertEquals(List.of("REQUEST_RECEIVED", "COMMITTED"), plan.trace());
        CrashPlan never = CrashPlan.none();
        never.reached(WriteStep.COMMITTED);
        assertEquals(List.of(), never.trace(), "a plan that lives for hours must not collect a trace");
    }
}
