package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.changelog.sim.SimResult;
import com.tutorials.changelog.sim.Simulation;
import com.tutorials.changelog.sim.Strategy;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * What the README concludes from the simulation, checked as properties. The exact numbers are in
 * {@code golden/load_test.json}. The conclusions must also hold for other seeds, or they would be
 * luck.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class LoadSimulationTest {

    private static SimResult golden(Strategy strategy, boolean stops) {
        return GoldenScenarios.SIMULATION.stream()
                .filter(r -> r.strategy() == strategy && r.invalidatorStops() == stops).findFirst().orElseThrow();
    }

    @ParameterizedTest
    @ValueSource(longs = {42, 1, 2})
    void onlyAppDeletesLeaveStaleKeysAndTheLogBoundsStaleness(long seed) {
        SimResult app = Simulation.run(Strategy.APP, false, seed);
        assertTrue(app.staleKeysAtEnd() > 0, "keys of app servers that died");
        assertTrue(app.longestStaleMs() > 5_000);
        for (Strategy s : new Strategy[] {Strategy.LOG_UNBATCHED, Strategy.LOG_BATCHED, Strategy.BOTH}) {
            SimResult r = Simulation.run(s, false, seed);
            assertEquals(0, r.staleKeysAtEnd(), s.label());
            // Log lag 2 ms, a round 1 ms, the flush delay and half a round trip.
            assertTrue(r.longestStaleMs() < (s == Strategy.LOG_UNBATCHED ? 3.2 : 8.2), s.label() + " " + r.longestStaleMs());
        }
    }

    @ParameterizedTest
    @ValueSource(longs = {42, 1, 2})
    void withoutVersionsAnOldFillOutlivesItsDelete(long seed) {
        double with = Simulation.run(Strategy.LOG_BATCHED, false, seed).longestStaleMs();
        double without = Simulation.run(Strategy.LOG_NO_VERSIONS, false, seed).longestStaleMs();
        assertTrue(without > 1.5 * with, with + " and " + without);
    }

    @Test
    void batchingHalvesThePacketsAndAppDeletesAddTheirOwn() {
        long unbatched = golden(Strategy.LOG_UNBATCHED, false).packets();
        long batched = golden(Strategy.LOG_BATCHED, false).packets();
        long both = golden(Strategy.BOTH, false).packets();
        assertTrue(batched < 0.6 * unbatched, batched + " of " + unbatched);
        assertTrue(both > 1.4 * unbatched, both + " of " + unbatched);
    }

    @Test
    void bothTogetherGiveTheFewestStaleReadsAndSurviveAStop() {
        SimResult both = golden(Strategy.BOTH, false);
        assertTrue(both.staleReads() < golden(Strategy.LOG_UNBATCHED, false).staleReads());
        assertTrue(both.staleReads() < golden(Strategy.APP, false).staleReads());
        SimResult bothStopped = golden(Strategy.BOTH, true);
        SimResult logStopped = golden(Strategy.LOG_BATCHED, true);
        assertTrue(bothStopped.staleReads() < logStopped.staleReads() / 5);
        assertEquals(0, bothStopped.staleKeysAtEnd());
        assertEquals(0, logStopped.staleKeysAtEnd(), "the replay finds everything");
    }

    @Test
    void theStopIsVisibleOnlyInItsTwoSeconds() {
        SimResult r = golden(Strategy.LOG_BATCHED, true);
        assertEquals(20, r.staleBySecond().size());
        assertEquals(r.staleReads(), r.staleBySecond().stream().mapToLong(n -> n).sum());
        for (int second = 0; second < 20; second++) {
            long n = r.staleBySecond().get(second);
            assertTrue(second == 8 || second == 9 ? n > 1_000 : n < 150, "second " + second + ": " + n);
        }
    }

    @Test
    void bugTheDeletesOfTheFirstInsertsMustNotCountAsUselessDeletes() {
        // The same writes and the same reads: it must not matter much who deletes.
        double app = golden(Strategy.APP, false).usefulPercent();
        assertEquals(app, golden(Strategy.LOG_UNBATCHED, false).usefulPercent(), 2);
        assertEquals(app, golden(Strategy.LOG_BATCHED, false).usefulPercent(), 2);
        // With both, every key is deleted twice, so about half of the deletes find nothing to remove.
        assertEquals(app / 2, golden(Strategy.BOTH, false).usefulPercent(), 2);
    }

    @Test
    void databaseLoadDoesNotDependOnWhoDeletes() {
        double app = golden(Strategy.APP, false).dbReadsPerSecond();
        for (SimResult r : GoldenScenarios.SIMULATION) {
            assertEquals(app, r.dbReadsPerSecond(), 0.04 * app, r.strategy().label());
        }
    }
}
