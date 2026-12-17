package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.saga.examples.Scenarios;
import com.tutorials.saga.loadtest.SagaSimulation.Result;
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
        return results.stream().filter(r -> r.config().equals(name)).findFirst().orElseThrow();
    }

    @Test
    void thousandsOfSagasPerSecondWithFaultsAndACrashLeaveNothingInconsistent() {
        for (Result r : results) {
            if (r.config().contains("no dedupe")) {
                continue;
            }
            assertTrue(r.sagas() > 35_000, r.config());
            assertEquals(0, r.inconsistent(), r.config());
            assertEquals(0, r.doubleCharges(), r.config());
            assertEquals(0, r.stockImbalance(), r.config());
            assertEquals(r.sagas(), r.completed() + r.compensated() + r.stuck(), r.config());
            assertTrue(r.stuck() <= r.sagas() / 1_000, r.config() + " stuck " + r.stuck());
            assertTrue(r.dropped() > 1_000 && r.duplicated() > 1_000, r.config());
        }
    }

    @Test
    void withoutDedupeTheSameFaultsChargeCardsTwice() {
        Result bad = row("orchestration, no dedupe");
        assertTrue(bad.inconsistent() > 100, "inconsistent " + bad.inconsistent());
        assertTrue(bad.doubleCharges() > 100, "double charges " + bad.doubleCharges());
    }

    @Test
    void aShortLeaseBoundsTheTailAfterACrash() {
        Result shortLease = row("orchestration, lease 2 s");
        Result longLease = row("orchestration, lease 10 s");
        assertTrue(shortLease.takeoverMs() < 3_000, "takeover " + shortLease.takeoverMs());
        assertTrue(longLease.takeoverMs() > 10_000, "takeover " + longLease.takeoverMs());
        assertTrue(longLease.p99Ms() > 3 * shortLease.p99Ms());
        assertTrue(shortLease.resumed() > 0);
        assertEquals(List.of(8, 8, 8, 8), shortLease.partitionsBefore());
        assertEquals(0, (int) shortLease.partitionsAfter().get(1));
        assertEquals(shortLease.partitionsBefore(), shortLease.partitionsRestored());
    }

    @Test
    void choreographyAndOrchestrationReachTheSameOutcomes() {
        Result orch = row("orchestration, lease 2 s");
        Result chor = row("choreography");
        assertTrue(Math.abs(orch.completed() - chor.completed()) < orch.sagas() / 1_000);
        assertTrue(chor.messagesPerSaga() < orch.messagesPerSaga());
    }
}
