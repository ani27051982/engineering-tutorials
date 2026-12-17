package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.eventsourcing.loadtest.CommandSimulation;
import com.tutorials.eventsourcing.loadtest.CommandSimulation.Result;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The shape of the load-test table: what partitioning fixes, what it does not fix, and
 * what a slow projection does to readers. Exact numbers live in golden/load_test.json.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class LoadSimulationTest {

    private static List<Result> results;

    @BeforeAll
    static void run() {
        results = CommandSimulation.runAll();
    }

    private static Result row(int i) {
        return results.get(i);
    }

    @Test
    void theSameSeedGivesTheSameNumbers() {
        Result again = CommandSimulation.run(CommandSimulation.Workload.standard(),
                CommandSimulation.standardConfigs().get(1));
        assertEquals(row(1), again);
    }

    @Test
    void onePartitionSaturatesAndConflictsPileUp() {
        Result one = row(0);
        Result four = row(1);
        assertTrue(one.busiestUtilization() > 0.9, "one partition does all the appends");
        assertTrue(one.p99Ms() > 5 * four.p99Ms(), one.p99Ms() + " vs " + four.p99Ms());
        assertTrue(one.conflicts() > 5 * four.conflicts(), "queueing widens the read-to-append race");
        assertTrue(one.failed() > 0, "some commands run out of retries");
        assertEquals(0, four.failed());
        assertTrue(four.throughputPerSec() > one.throughputPerSec());
    }

    @Test
    void morePartitionsDoNotFixAHotAggregate() {
        Result four = row(1);
        Result sixteen = row(2);
        assertTrue(sixteen.busiestUtilization() < four.busiestUtilization());
        assertTrue(sixteen.conflicts() > four.conflicts() / 2, "conflicts are per aggregate, not per partition");
        assertTrue(sixteen.hotAccountConflictShare() > 0.5, "one account causes most of them");
        assertTrue(sixteen.hottestPartitionShare() > 1.0 / 16 * 2, "Zipf skew: the hot account's partition is busier");
    }

    @Test
    void aSlowProjectionHurtsReadersNotWriters() {
        Result fast = row(2);
        Result slow = row(3);
        assertEquals(fast.p99Ms(), slow.p99Ms(), "commands do not wait for projections");
        assertEquals(fast.conflicts(), slow.conflicts());
        assertTrue(fast.stalenessP99Ms() < 10);
        assertTrue(slow.maxLagEvents() > 10_000, "the projection cannot keep up and falls behind");
        assertTrue(slow.stalenessP99Ms() > 1_000, "reads are seconds stale");
    }
}
