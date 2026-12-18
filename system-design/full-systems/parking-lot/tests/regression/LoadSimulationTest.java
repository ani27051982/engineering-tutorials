package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.parking.loadtest.LoadSimulation;
import com.tutorials.parking.sim.ContentionSimulation;
import com.tutorials.parking.sim.SearchStalenessSimulation;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The shape of the load-test results, on top of the exact numbers in
 * {@code golden/load_test.json} and {@code golden/multi_site_search.json}: what must hold
 * whatever the tuning.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class LoadSimulationTest {

    private static final List<Map<String, Object>> RUSH = LoadSimulation.runAll();
    private static final List<Map<String, Object>> BURST = ContentionSimulation.sweep(LoadSimulation.SEED);

    private static Map<String, Object> rush(String name) {
        return RUSH.stream().filter(r -> r.get("config").equals(name)).findFirst().orElseThrow();
    }

    private static Map<String, Object> burst(int rate, String allocator, String strategy) {
        return BURST.stream().filter(r -> ((Number) r.get("ratePerSecond")).intValue() == rate
                && r.get("allocator").equals(allocator) && r.get("strategy").equals(strategy)).findFirst().orElseThrow();
    }

    private static double num(Map<String, Object> m, String key) {
        return ((Number) m.get(key)).doubleValue();
    }

    @Test
    void everyRushConfigurationSawTheSameTrafficAndAccountsForEveryCar() {
        for (Map<String, Object> r : RUSH) {
            assertEquals(num(RUSH.get(0), "entryRequests"), num(r, "entryRequests"), (String) r.get("config"));
            assertEquals(num(r, "entryRequests"), num(r, "admitted") + num(r, "turnedAwayFull"), (String) r.get("config"));
            assertEquals(20.0, num(r, "gates"));
            assertEquals(0.0, num(r, "errorRate"), "a full garage is an answer, not an error");
        }
    }

    @Test
    void theSafeAllocatorsNeverDoubleAssignAndTheFixedPaymentsNeverDoubleCharge() {
        for (Map<String, Object> r : RUSH) {
            boolean bug = ((String) r.get("config")).contains("(bug)");
            if (!"naive".equals(r.get("allocator"))) {
                assertEquals(0.0, num(r, "doubleAssignedSpots"), (String) r.get("config"));
            }
            if (!bug) {
                assertEquals(0.0, num(r, "doubleCharges"), (String) r.get("config"));
            }
        }
        assertTrue(num(rush("cas, fresh retry key (bug)"), "doubleCharges") > 0,
                "a fresh key per retry turns timeouts after a charge into double charges");
        assertTrue(num(rush("naive, event rush"), "doubleAssignedSpots") >= num(rush("naive, normal rush"),
                "doubleAssignedSpots"), "the race is rarer at normal rates, not gone");
    }

    @Test
    void serviceSideAllocationHalvesEntryLatencyAndExitsMeetTheirBudget() {
        Map<String, Object> naive = rush("naive, event rush");
        Map<String, Object> cas = rush("cas nearest, event rush");
        assertTrue(num(cas, "entryP50Ms") < num(naive, "entryP50Ms") * 0.6, "one round trip instead of two");
        for (Map<String, Object> r : RUSH) {
            assertTrue(num(r, "entryP99Ms") < 300, "entry p99 under the 300 ms SLO: " + r.get("config"));
            assertTrue(num(r, "exitP95Ms") < 1_000, "exit p95 under 1 s: " + r.get("config"));
            assertTrue(num(r, "exitP99Ms") < 3_000, "exit p99 under 3 s even with payment timeouts");
        }
        assertTrue(num(rush("cas spread, event rush"), "laneQueueP95Ms") > 1_000,
                "in the event rush the lane, not the service, is the bottleneck");
    }

    @Test
    void theBookingBurstShowsWhereEachAllocatorBreaks() {
        for (Map<String, Object> r : BURST) {
            if (!"naive".equals(r.get("allocator"))) {
                assertEquals(0.0, num(r, "doubleAssignedSpots"), r.toString());
                assertEquals(ContentionSimulation.BOOKINGS, num(r, "booked") + num(r, "failed"), r.toString());
            }
        }
        assertTrue(num(burst(2000, "naive", "nearest"), "doubleAssignedSpots") > 100);
        assertTrue(num(burst(50, "naive", "nearest"), "doubleAssignedSpots")
                < num(burst(2000, "naive", "nearest"), "doubleAssignedSpots"));
        Map<String, Object> lock = burst(2000, "floor-lock", "nearest");
        Map<String, Object> cas = burst(2000, "cas", "nearest");
        Map<String, Object> spread = burst(2000, "cas", "spread");
        assertTrue(num(lock, "p99Ms") > 10 * num(cas, "p99Ms"), "one hot floor lock queues every gate");
        assertTrue(num(lock, "achievedPerSecond") < 0.5 * num(cas, "achievedPerSecond"));
        assertTrue(num(cas, "conflictsPerBooking") > 1, "nearest-first CAS fights over the same few bays");
        assertTrue(num(spread, "conflictsPerBooking") < 0.25 * num(cas, "conflictsPerBooking"),
                "spreading candidates removes most CAS conflicts");
    }

    @Test
    void searchIsEventuallyConsistentAndTheAnomalyGrowsWithLag() {
        List<Map<String, Object>> s = SearchStalenessSimulation.sweep(42);
        Map<String, Double> pct = new java.util.HashMap<>();
        for (Map<String, Object> r : s) {
            pct.put((String) r.get("config"), num(r, "arrivedToFullPct"));
        }
        assertTrue(pct.get("lag 600 s") > pct.get("lag 5 s"), "stale counts send more drivers to full garages");
        assertTrue(pct.get("lag 600 s, margin") < pct.get("lag 600 s"), "a safety margin helps when the lag is long");
        assertEquals(0.0, pct.get("lag 600 s, reserve on search"), "a hold at search time removes the anomaly");
        assertTrue(pct.get("lag 5 s") > 0, "even a fresh count can be beaten by a walk-in: that is eventual consistency");
    }
}
