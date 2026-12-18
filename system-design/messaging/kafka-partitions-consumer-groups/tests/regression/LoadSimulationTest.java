package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.kafka.examples.Scenarios;
import com.tutorials.kafka.sim.Result;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Invariants of the deterministic load test (the numbers themselves are in
 * golden/load_test.json).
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
    void aBrokerCrashAndAConsumerCrashLoseNothingAndKeepKeyOrder() {
        for (Result r : results) {
            assertTrue(r.produced() > 290_000, r.config());
            assertEquals(r.produced(), r.acked(), r.config());
            assertEquals(0, r.failed(), r.config());
            assertEquals(0, r.lost(), r.config());
            assertEquals(0, r.logDuplicates(), r.config() + ": idempotence keeps retries from writing twice");
            assertEquals(0, r.outOfOrder(), r.config());
            assertEquals(4, r.leaderElections(), r.config() + ": 4 partitions led by broker 2 move");
            assertTrue(r.retries() > 0, r.config() + ": the crash forces retries");
            assertTrue(r.duplicatesProcessed() <= 20, r.config() + ": only records in flight at the consumer crash");
        }
    }

    @Test
    void lingerTradesASmallLatencyCostForFarFewerRequests() {
        Result l0 = row("linger 0 ms");
        Result l5 = row("linger 5 ms");
        assertTrue(l5.requests() * 2 < l0.requests(), l5.requests() + " vs " + l0.requests());
        assertTrue(l5.avgBatchRecords() > 3 * l0.avgBatchRecords());
        assertTrue(l5.compressionRatio() < l0.compressionRatio(), "bigger batches compress better");
        assertTrue(l5.brokerUtilization() < l0.brokerUtilization());
        assertTrue(l5.produceP50() > l0.produceP50(), "linger adds to the median");
    }

    @Test
    void aHotKeyOverloadsOnePartitionAndSaltingSpreadsIt() {
        Result base = row("linger 5 ms");
        Result hot = row("hot key 30%");
        Result salted = row("hot key salted x8");
        assertTrue(base.hottestPartitionShare() < 0.12);
        assertTrue(hot.hottestPartitionShare() > 0.33);
        assertTrue(hot.maxPartitionLag() > 5 * base.maxPartitionLag());
        assertTrue(hot.e2eP99() > 4 * base.e2eP99());
        assertTrue(hot.backlog() > 0, "the hot partition is still behind when the run ends");
        assertTrue(salted.hottestPartitionShare() < 0.2);
        assertTrue(salted.maxPartitionLag() * 4 < hot.maxPartitionLag());
        assertEquals(0, salted.backlog());
    }
}
