package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.messagequeue.loadtest.ReplicationSimulation;
import com.tutorials.messagequeue.loadtest.ReplicationSimulation.Result;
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

    private static final List<Result> RESULTS = ReplicationSimulation.runAll();

    private static Result named(String prefix) {
        return RESULTS.stream().filter(r -> r.config().startsWith(prefix)).findFirst().orElseThrow();
    }

    @Test
    void sameSeedSameNumbers() {
        assertEquals(RESULTS, ReplicationSimulation.runAll());
    }

    @Test
    void acksAllWithThreeReplicasLosesNothingAndDropsNothing() {
        Result r = named("RF=3, acks=all");
        assertEquals(0, r.lost());
        assertEquals(0, r.failed());
        assertEquals(0, r.duplicates(), "idempotent producer");
        assertEquals(r.sent(), r.acked());
    }

    @Test
    void acksOneLosesAFewAcknowledgedRecordsAndOneReplicaLosesThousands() {
        Result one = named("RF=3, acks=1");
        Result single = named("RF=1");
        assertTrue(one.lost() > 0 && one.lost() < 100, "acked but not yet copied when broker 1 died: " + one.lost());
        assertTrue(single.lost() > 1_000, "RF=1: the disk was the only copy: " + single.lost());
        assertTrue(single.failed() > 0, "RF=1: partitions offline until the replacement came up");
    }

    @Test
    void durabilityCostsLatency() {
        Result one = named("RF=3, acks=1");
        Result all = named("RF=3, acks=all");
        assertTrue(all.p50Ms() > 2 * one.p50Ms(), "acks=all waits for a follower fetch round trip");
        // The p99 would not show it: paused leaders and the failover put it above 100 ms for both.
        assertTrue(all.p95Ms() > 5 * one.p95Ms(), "a GC-paused follower holds acks=all until it leaves the ISR");
        assertTrue(all.isrShrinks() > 0);
    }
}
