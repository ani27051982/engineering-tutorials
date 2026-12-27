package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.writepolicies.policy.Policy;
import com.tutorials.writepolicies.sim.Faults;
import com.tutorials.writepolicies.sim.SimResult;
import com.tutorials.writepolicies.sim.Simulation;
import com.tutorials.writepolicies.sim.Workload;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The load simulation's conclusions, checked as properties (the exact numbers are in
 * {@code golden/load_test.json}, compared by {@link GoldenFilesTest}).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class LoadSimulationTest {

    private static final List<SimResult> RESULTS = Simulation.runAll();
    private static final String READ_HEAVY = "95/5";
    private static final String HOT = "50/50 hot";

    private static SimResult r(String policy, String workload) {
        return RESULTS.stream().filter(x -> x.policy().equals(policy) && x.workload().equals(workload))
                .findFirst().orElseThrow();
    }

    @Test
    void onlyWriteBackWithoutDurabilityLosesAcknowledgedWrites() {
        for (SimResult x : RESULTS) {
            if (x.policy().equals("write-back")) {
                assertTrue(x.lostWrites() > 0, x.workload() + ": the crash loses dirty records");
            } else {
                assertEquals(0, x.lostWrites(), x.policy() + " " + x.workload());
            }
        }
    }

    @Test
    void plainCacheAsideServesStaleReadsAndLeasesOrVersionsRemoveThem() {
        for (String w : List.of(READ_HEAVY, HOT)) {
            assertTrue(r("cache-aside", w).staleReads() > 100, w + ": the read-miss/write race fills old values");
            assertEquals(0, r("cache-aside-leases", w).staleReads(), w);
            assertEquals(0, r("read-through", w).staleReads(), w);
            assertEquals(0, r("refresh-ahead", w).staleReads(), w);
            assertEquals(0, r("write-through", w).staleReads(), w + ": a late, overtaken write is not cached");
        }
        assertTrue(r("cache-aside-leases", READ_HEAVY).staleSetsRejected() > 0, "leases refused the stale fills");
    }

    @Test
    void writeBackAcknowledgesInACacheRoundTripAndCutsDatabaseWriteCalls() {
        for (String w : List.of(READ_HEAVY, HOT)) {
            SimResult through = r("write-through", w);
            SimResult back = r("write-back", w);
            assertTrue(back.writeP50() < through.writeP50() / 10, w + ": write p50 " + back.writeP50());
            assertTrue(back.dbWritesPerSec() < through.dbWritesPerSec() / 5, w + ": batching");
            assertTrue(back.dbRowsPerSec() < through.dbRowsPerSec(), w + ": coalescing writes fewer rows");
        }
        SimResult hot = r("write-back", HOT);
        assertTrue(hot.dbRowsPerSec() < r("write-through", HOT).dbRowsPerSec() / 2,
                "hot keys coalesce: more than half the row writes are saved");
    }

    @Test
    void durableWriteBackCostsALittleWriteLatency() {
        double plain = r("write-back", READ_HEAVY).writeP50();
        double wal = r("write-back-wal", READ_HEAVY).writeP50();
        double replicated = r("write-back-replicated", READ_HEAVY).writeP50();
        assertTrue(wal > plain && replicated > plain);
        assertTrue(wal < 1.0 && replicated < 1.0, "still far below a 4 ms database write");
    }

    @Test
    void updatingTheCacheOnWriteKeepsHotKeysHotUnderAWriteHeavyLoad() {
        assertTrue(r("write-through", HOT).hitRatio() > r("cache-aside", HOT).hitRatio() + 0.3,
                "delete-on-write turns every hot write into a miss");
        assertTrue(r("cache-aside", HOT).readP99() > 10, "and those misses queue on the database");
        assertTrue(r("write-through", HOT).readP99() < 5);
    }

    @Test
    void refreshAheadHasTheBestHitRatioUnderTheReadHeavyLoad() {
        double best = r("refresh-ahead", READ_HEAVY).hitRatio();
        for (SimResult x : RESULTS) {
            if (x.workload().equals(READ_HEAVY)) {
                assertTrue(x.hitRatio() <= best, x.policy());
            }
        }
    }

    @Test
    void withoutTheNodeCrashOnlyPlainCacheAsideServesStaleReads() {
        Faults noCrash = new Faults(null, 0, 0, 0, Faults.standard().dbFailureRate());
        for (Policy p : Simulation.policies()) {
            SimResult x = Simulation.run(p, Workload.readHeavy(), noCrash);
            if (p == Policy.CACHE_ASIDE) {
                assertTrue(x.staleReads() > 100, "the read/write race needs no crash");
            } else {
                assertEquals(0, x.staleReads(), p.id() + ": its stale reads all came from the node loss");
            }
            assertEquals(0, x.lostWrites(), p.id());
        }
    }

    @Test
    void bugOneRefusedDatabaseCallDuringANodeChangeEndedTheRun() {
        // One database call in three fails, so detection or restart needs more than one try.
        Faults unlucky = new Faults("cache-2", 600_000, 50_000, 800_000, 0.34);
        for (Policy p : List.of(Policy.WRITE_BACK_WAL, Policy.WRITE_BACK_REPLICATED)) {
            for (long seed = 1; seed <= 5; seed++) {
                Workload w = new Workload("unlucky", 1_000, 0.5, 500, 0.9, 1_000_000, seed);
                assertEquals(0, Simulation.run(p, w, unlucky).lostWrites(), p.id() + " seed " + seed);
            }
        }
    }

    @Test
    void everyRunServedRoughlyFiftyThousandRequests() {
        for (SimResult x : RESULTS) {
            long total = x.reads() + x.writes();
            assertTrue(total > 49_000 && total < 51_000, x.policy() + " " + x.workload() + ": " + total);
        }
    }
}
