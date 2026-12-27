package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.ridesharing.loadtest.CitySimulation;
import com.tutorials.ridesharing.loadtest.CitySimulation.Ingestion;
import com.tutorials.ridesharing.loadtest.CitySimulation.Result;
import com.tutorials.ridesharing.loadtest.CitySimulation.Surge;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The shape of the load-test table: what leases prevent, what batching buys, what the
 * location path absorbs and what smoothing does to surge. Exact numbers live in
 * golden/load_test.json.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class LoadSimulationTest {

    private static List<CitySimulation.Run> runs() {
        return SimulationRuns.standard();
    }

    private static Result row(int i) {
        return runs().get(i).result();
    }

    @Test
    void blindWritesDoubleAssignDriversAndLeasesNeverDo() {
        assertTrue(row(0).doubleAssignments() > 0, "the unsafe baseline shows the anomaly");
        for (int i = 1; i < 4; i++) {
            assertEquals(0, row(i).doubleAssignments(), row(i).config());
        }
        assertTrue(row(1).leaseConflicts() > 1_000, "a stale view offers busy drivers; the lease refuses");
        assertEquals(0, row(2).leaseConflicts(), "a batch never offers one driver twice");
    }

    @Test
    void batchingLowersPickupTimesAndTheTailMost() {
        Result greedy = row(1);
        Result batched2 = row(2);
        Result batched5 = row(3);
        assertTrue(batched2.pickupMeanSec() < greedy.pickupMeanSec());
        assertTrue(batched5.pickupMeanSec() < batched2.pickupMeanSec(), "a longer window, more to choose from");
        assertTrue(batched5.pickupP95Sec() < greedy.pickupP95Sec());
        assertTrue(batched5.waitP50Sec() > greedy.waitP50Sec(), "the price: riders wait for the batch");
        for (int i = 1; i < 4; i++) {
            assertTrue(row(i).matchRate() > 0.97, row(i).config() + " matches almost every rider");
        }
    }

    @Test
    void theLocationPathAbsorbsTheLoadWithoutShedding() {
        Ingestion in = runs().get(2).ingestion();
        CitySimulation.Workload w = CitySimulation.Workload.standard();
        double expectedRate = w.drivers() * 1000.0 / w.pingIntervalMs();
        assertTrue(in.pingsPerSec() > expectedRate * 0.95, "about one ping per driver every 4 s: " + in.pingsPerSec());
        assertEquals(0, in.shed());
        assertTrue(in.stale() > 0, "duplicates and reordered pings are dropped");
        assertTrue(in.expiredDrivers() > 0, "silent phones leave the index");
        assertTrue(in.applyLagMaxMs() < 15_000, "even the stalled partition catches up within the TTL");
        assertTrue(in.busiestShareAfterSplit() < in.busiestShareHashOnly(), "splitting the hot cells helps");
        assertTrue(in.applyLagP50Ms() <= 500, "drains run every 500 ms");
    }

    @Test
    void theRouterOutageIsServedFromStaleTreesAndTheFallback() {
        Result r = row(2);
        assertTrue(r.etaStale() > 0);
        assertTrue(r.etaFallbacks() > 0);
        assertTrue(r.breakerOpens() > 0);
    }

    @Test
    void smoothingStopsTheSurgeFromFlapping() {
        Surge s = runs().get(2).surge();
        assertTrue(s.smoothedChanges() < s.rawChanges() / 2, s.smoothedChanges() + " vs " + s.rawChanges());
        assertTrue(s.smoothedReversals() < s.rawReversals());
        assertTrue(s.smoothed().stream().mapToLong(Long::longValue).max().orElse(0) >= 250,
                "the spike still raises the price");
        assertEquals(100, s.smoothed().getLast(), "and the price is normal again when the crowd has gone");
    }

    @Test
    void theSameSeedGivesTheSameNumbers() {
        CitySimulation.Run again = CitySimulation.run(CitySimulation.Workload.standard(),
                CitySimulation.standardConfigs().get(2));
        assertEquals(runs().get(2), again);
    }
}
