package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.degradation.examples.Scenarios;
import com.tutorials.degradation.loadtest.LoadTestMain;
import com.tutorials.degradation.sim.ChaosSimulation.Result;
import java.util.List;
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

    private final List<Result> results = Scenarios.cachedResults();

    private Result row(String name) {
        return results.stream().filter(r -> r.name().equals(name)).findFirst().orElseThrow();
    }

    @Test
    void everyConfigurationSawTheSameTraffic() {
        for (Result r : results) {
            assertTrue(r.pages() > 78_000 && r.pages() < 84_000, r.name() + " " + r.pages());
            assertEquals(r.pages(), r.full() + r.degraded() + r.failed(), r.name());
        }
    }

    @Test
    void theFullDesignMeetsItsTargetsUnderChaos() {
        Result d = row("full design");
        assertTrue(d.successPct() >= LoadTestMain.SUCCESS_TARGET, "served " + d.successPct());
        assertTrue(d.revenuePct() >= LoadTestMain.REVENUE_TARGET, "revenue " + d.revenuePct());
        assertTrue(d.p99Ms() < 200, "p99 within the 200 ms budget: " + d.p99Ms());
        assertTrue(d.degradedPct() > 30, "most of the damage is absorbed as degraded pages");
        assertTrue(d.breakerOpens() > 0 && d.levelChanges() > 0);
        assertTrue(d.levelChanges() <= 6, "no flapping: " + d.levelChanges());
    }

    @Test
    void eachLayerOfTheDesignBuysAvailability() {
        Result none = row("all or nothing");
        Result fallbacks = row("timeouts + fallbacks");
        Result design = row("full design");
        assertTrue(none.successPct() < 85, "all or nothing " + none.successPct());
        assertTrue(none.p99Ms() > 1_000, "all or nothing waits for the slowest dependency");
        assertTrue(fallbacks.successPct() > none.successPct() + 10);
        assertTrue(design.successPct() > fallbacks.successPct() + 2);
        assertTrue(design.revenuePct() > fallbacks.revenuePct() + 3);
        assertTrue(design.shed() < fallbacks.shed() / 10, "the brownout restores capacity in the flash sale");
    }

    @Test
    void anExpensiveFallbackTurnsAPartialOutageIntoAnOutage() {
        Result bad = row("full design, DB fallback");
        Result design = row("full design");
        assertTrue(bad.successPct() < 60, "served " + bad.successPct());
        assertTrue(design.successPct() - bad.successPct() > 40);
        // ap never lost recommendations, so ap is the one region that stays healthy
        assertTrue(bad.regions().get("ap").revenuePct() > 95);
        assertTrue(bad.regions().get("eu").revenuePct() < 30);
    }

    @Test
    void degradingGloballyPunishesHealthyRegions() {
        Result global = row("full design, global scope");
        Result design = row("full design");
        assertEquals(1, global.regions().get("ap").maxLevel(), "ap was browned out for a us flash sale");
        assertEquals(0, design.regions().get("ap").maxLevel());
        assertTrue(design.regions().get("ap").revenuePct() - global.regions().get("ap").revenuePct() > 2);
        assertTrue(design.revenuePct() > global.revenuePct());
    }
}
