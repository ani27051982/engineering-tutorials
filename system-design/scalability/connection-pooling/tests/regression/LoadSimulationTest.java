// Author: Animesh Kumar Dubey
package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.pool.sim.LoadSimulation;
import com.tutorials.pool.sim.LoadSimulation.Result;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The shape of the load-test result, on top of the exact numbers in
 * {@code golden/load_test.json}: what must hold whatever the tuning.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class LoadSimulationTest {

    private static List<Result> results;

    @BeforeAll
    static void run() {
        results = LoadSimulation.runAll();
    }

    private static Result row(String prefix) {
        return results.stream().filter(r -> r.config().startsWith(prefix)).findFirst().orElseThrow();
    }

    @Test
    void everyConfigurationSeesTheSameArrivals() {
        long requests = results.get(0).requests();
        assertTrue(requests > 30_000);
        results.forEach(r -> assertEquals(requests, r.requests(), r.config()));
    }

    @Test
    void aSmallPoolNearTheCoreCountBeatsNoPoolAndBigPools() {
        Result none = row("no pool");
        Result small = row("pool 2 x 10 (20");
        Result mid = row("pool 4 x 10");
        Result big = row("pool 25 x 10");
        assertTrue(none.errors() * 2 > none.requests(), "connect per request fails most requests");
        assertTrue(small.goodputPerSec() > mid.goodputPerSec());
        assertTrue(mid.goodputPerSec() > big.goodputPerSec());
        assertTrue(small.errors() * 20 < small.requests(), "under 5% errors through a burst and a failover");
        assertEquals(250, big.peakDbSessions());
    }

    @Test
    void poolsNeverExceedTheirSizeOnTheDatabaseAndAbsorbTheFailover() {
        for (Result r : results) {
            if (!r.config().startsWith("pool")) {
                continue;
            }
            assertEquals(0, r.broken(), r.config() + ": stale connections must be retried, not returned");
            assertTrue(r.created() <= 2L * r.peakDbSessions(), r.config() + ": one refill after the failover");
        }
    }

    @Test
    void acquireTimeoutCloseToTheClientDeadlineShedsNothingHere() {
        Result tight = row("pool 2 x 10 (20");
        Result loose = row("pool 2 x 10, acquire timeout 900");
        assertTrue(tight.timeouts() > 0);
        assertEquals(0, loose.errors());
        assertTrue(loose.p99Ms() > tight.p99Ms(), "the price: some requests wait longer");
    }
}
