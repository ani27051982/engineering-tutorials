package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.outbox.loadtest.OutboxSimulation;
import com.tutorials.outbox.loadtest.OutboxSimulation.Result;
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

    private static final List<Result> RESULTS = OutboxSimulation.runAll();

    private static Result named(String name) {
        return RESULTS.stream().filter(r -> r.config().equals(name)).findFirst().orElseThrow();
    }

    @Test
    void everyConfigurationLosesNothingAppliesNothingTwiceAndKeepsOrder() {
        for (Result r : RESULTS) {
            assertEquals(0, r.lostEvents(), r.config() + ": lost events");
            assertEquals(0, r.duplicatesApplied(), r.config() + ": duplicates applied");
            assertEquals(0, r.outOfOrder(), r.config() + ": out-of-order applies");
            assertTrue(r.events() > 29_000, r.config() + ": about 30,000 events were written");
        }
    }

    @Test
    void oneRelayCannotKeepUpButFourCan() {
        Result one = named("polling, 1 relay, 100 ms");
        Result four = named("polling, 4 relays, 100 ms");
        Result eight = named("polling, 8 relays, 100 ms");
        assertTrue(one.throughputPerSec() < 2_000, "one relay publishes less than the 3,000/s written");
        assertTrue(one.p99Ms() > 5_000, "so its backlog and lag keep growing: " + one.p99Ms());
        assertTrue(four.throughputPerSec() > 2_900 && four.p99Ms() < 500, "four relays keep up");
        assertTrue(eight.p50Ms() < four.p50Ms(), "eight relays: shorter cycles, lower lag");
    }

    @Test
    void shorterPollingIntervalTradesDatabaseLoadForLag() {
        Result slow = named("polling, 4 relays, 100 ms");
        Result fast = named("polling, 4 relays, 20 ms");
        assertTrue(fast.p99Ms() < slow.p99Ms() / 2);
        assertTrue(fast.pollQueriesPerSec() > 2 * slow.pollQueriesPerSec());
    }

    @Test
    void logTailingHasTheLowestLagAndNoPollingQueries() {
        Result cdc = named("log tailing (CDC)");
        for (Result r : RESULTS) {
            if (!r.config().startsWith("log tailing")) {
                assertTrue(cdc.p99Ms() < r.p50Ms(), "CDC p99 below every polling p50 (" + r.config() + ")");
            }
        }
        assertEquals(0, cdc.pollQueriesPerSec());
        assertEquals(0, cdc.rowsScannedPerSec(), "the outbox table stays empty");
        assertTrue(cdc.logRecordsReadPerSec() > 10_000);
    }

    @Test
    void faultsCauseDuplicatesAndParkingButTheInboxHoldsTheLine() {
        for (String name : List.of("polling, 4 relays + faults", "log tailing (CDC) + faults")) {
            Result r = named(name);
            assertTrue(r.duplicatesPublished() > 0, name + ": crashes and lost acks publish duplicates");
            assertEquals(r.duplicatesPublished(), r.naiveDuplicateApplies(),
                    name + ": a consumer without an inbox applies every duplicate");
            assertTrue(r.parked() > 0, name + ": reordered deliveries were parked, not applied early");
            // About 30,000 writes, every 5,000th is poison: 5 with this seed (29,9xx arrivals).
            assertEquals(5, r.deadLettered(), name + ": every poison write dead-lettered, nothing else");
            assertTrue(r.p99Ms() > 1_000, name + ": the broker outage and the waits for leases show in the tail");
        }
        assertTrue(named("polling, 4 relays + faults").fencedRows() > 0, "the paused relay was "
                + "fenced when it tried to mark rows another relay had re-claimed (the crashed one never tried)");
    }

    @Test
    void sameSeedSameNumbers() {
        assertEquals(RESULTS.get(4), OutboxSimulation.run(OutboxSimulation.Workload.standard(),
                OutboxSimulation.configs().get(4)));
    }
}
