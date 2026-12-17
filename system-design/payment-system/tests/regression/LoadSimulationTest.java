package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.payments.loadtest.CheckoutSimulation.Result;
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

    private final List<Result> results = AdvancedGoldenScenarios.loadResults();

    private Result row(String name) {
        return results.stream().filter(r -> r.config().equals(name)).findFirst().orElseThrow();
    }

    @Test
    void noSafeConfigurationChargesACardTwiceOrUnbalancesTheBooks() {
        for (Result r : results) {
            assertEquals(0, r.ledgerImbalance(), r.config());
            assertTrue(r.hotBooksMatch(), r.config());
            if (!r.config().equals("blind retry on timeout")) {
                assertEquals(0, r.doubleCharges(), r.config());
            }
        }
    }

    @Test
    void theBlindRetryAntiPatternDoesChargeCardsTwice() {
        assertTrue(row("blind retry on timeout").doubleCharges() > 0);
    }

    @Test
    void aSecondProviderWithBreakersKeepsTheSuccessRateAndTheTailWhileOneDegrades() {
        Result one = row("1 PSP, no breaker");
        Result two = row("2 PSPs, health + breakers");
        assertTrue(two.successRate() > 0.95, "success " + two.successRate());
        assertTrue(two.successRate() > one.successRate() + 0.05);
        assertTrue(two.p99Ms() * 3 < one.p99Ms(), "p99 " + two.p99Ms() + " vs " + one.p99Ms());
        assertTrue(two.breakerOpens() >= 1);
    }

    @Test
    void subAccountsRemoveTheHotMerchantQueue() {
        Result subs = row("2 PSPs, health + breakers");
        Result single = row("2 PSPs, no sub-accounts");
        assertTrue(single.hotLockWaitP99Ms() > 100 * subs.hotLockWaitP99Ms(),
                single.hotLockWaitP99Ms() + " vs " + subs.hotLockWaitP99Ms());
        assertTrue(single.p99Ms() > subs.p99Ms());
        assertEquals(subs.authorizations(), single.authorizations(), "same traffic, only the queue differs");
    }

    @Test
    void theRiskFallbackIsUsedOnlyAroundTheSlowWindowAndReviewsLargeAmounts() {
        Result r = row("2 PSPs, health + breakers");
        assertTrue(r.riskFallbacks() > 0 && r.riskFallbacks() < r.checkouts() / 4);
        assertTrue(r.riskReviews() > 0);
    }
}
