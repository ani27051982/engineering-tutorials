package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.architectures.sim.SimResult;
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

    private static final String SPIKE = "spike";
    private static final String SLOW = "spike + slow payment provider";
    private static final String MONO = "monolith";
    private static final String BULKHEAD = "monolith + bulkhead";
    private static final String MICRO = "microservices";

    private static SimResult r(String architecture, String scenario) {
        List<SimResult> all = GoldenScenarios.simulation();
        return all.stream().filter(x -> x.architecture().equals(architecture) && x.scenario().equals(scenario))
                .findFirst().orElseThrow();
    }

    @Test
    void theRealDatabasesAgreeAfterEveryRun() {
        for (SimResult x : GoldenScenarios.simulation()) {
            assertTrue(x.consistent(), x.architecture() + " / " + x.scenario());
            assertTrue(x.requests() > 100_000 && x.requests() < 110_000, x.architecture() + ": " + x.requests());
        }
    }

    @Test
    void healthySpikeEveryoneServesEveryCheckoutAndTheMonolithIsFasterAndCheaper() {
        SimResult mono = r(MONO, SPIKE);
        SimResult micro = r(MICRO, SPIKE);
        assertEquals(100.0, mono.successRate());
        assertEquals(100.0, micro.successRate());
        assertEquals(7.0, micro.hopsPerCheckout(), "gateway to orders plus six internal calls");
        assertTrue(micro.checkoutP50() > mono.checkoutP50() + 5, "network hops cost latency");
        assertTrue(micro.readP99() > mono.readP99());
        assertTrue(micro.peakAppCores() > mono.peakAppCores(), "minimum instances per service and serialisation");
        assertTrue(micro.busyCoreSeconds() > mono.busyCoreSeconds() * 1.2);
        assertTrue(micro.peakProcesses() > 3 * mono.peakProcesses());
    }

    @Test
    void microservicesScaleOnlyTheHotServices() {
        String instances = r(MICRO, SPIKE).instances();
        assertTrue(instances.contains("catalog 9"), instances);
        assertTrue(instances.contains("payments 2") && instances.contains("inventory 2"), instances);
        assertTrue(r(MONO, SPIKE).instances().startsWith("monolith "), "every module is replicated together");
    }

    @Test
    void aSlowPaymentProviderHurtsCatalogReadsOnlyWhenTheyShareThreadsWithCheckout() {
        SimResult mono = r(MONO, SLOW);
        assertTrue(mono.blastRadiusPct() > 1, "blast radius " + mono.blastRadiusPct());
        assertTrue(mono.readFailed() > 100, "reads failed: " + mono.readFailed());
        assertEquals(0.0, r(BULKHEAD, SLOW).blastRadiusPct(), "a bulkhead isolates checkout inside the process");
        assertEquals(0, r(BULKHEAD, SLOW).readFailed());
        assertEquals(0.0, r(MICRO, SLOW).blastRadiusPct(), "a process boundary isolates it too");
        assertEquals(0, r(MICRO, SLOW).readFailed());
    }

    @Test
    void checkoutsSufferInEveryArchitectureWhileThePaymentProviderIsSlow() {
        for (String a : List.of(MONO, BULKHEAD, MICRO)) {
            SimResult x = r(a, SLOW);
            assertTrue(x.successRate() > 50 && x.successRate() < 80, a + ": " + x.successRate());
            assertTrue(x.checkoutP99() >= 2_000, a + ": " + x.checkoutP99());
        }
    }

    @Test
    void onlyTheSagaConfirmsOrdersAfterTheCustomerWasToldTheyFailed() {
        assertTrue(r(MICRO, SLOW).lateConfirmed() > 0, "the gateway timed out while the saga finished");
        assertEquals(0, r(MONO, SLOW).lateConfirmed());
        assertTrue(r(MICRO, SLOW).compensations() > 500);
        assertTrue(r(MONO, SLOW).compensations() > 500, "the monolith has the payment to undo, and only that");
        assertEquals(0, r(MONO, SPIKE).compensations(), "a declined card leaves nothing to undo there");
    }
}
