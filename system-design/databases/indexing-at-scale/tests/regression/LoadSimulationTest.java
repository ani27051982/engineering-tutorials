package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.indexing.sim.DiskModel;
import com.tutorials.indexing.sim.IndexWriteSim;
import com.tutorials.indexing.sim.ShardSim;
import com.tutorials.indexing.sim.Simulation;
import com.tutorials.indexing.sim.StorageSim;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The headline claims of the load simulation, as properties rather than exact numbers (the
 * exact numbers are in golden/load_test.json): what the README says must stay true.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class LoadSimulationTest {

    private static final Simulation.Results R = Simulation.runAll();

    private static StorageSim.Result engine(String name, String workload) {
        return R.storage().stream().filter(r -> r.engine().equals(name) && r.workload().equals(workload))
                .findFirst().orElseThrow();
    }

    private static ShardSim.Result shard(ShardSim.Index i) {
        return R.shards().stream().filter(r -> r.index() == i).findFirst().orElseThrow();
    }

    @Test
    void theLsmTradesReadCostForWriteAmplification() {
        for (String w : List.of("read-heavy", "write-heavy")) {
            StorageSim.Result btree = engine("B+ tree", w);
            StorageSim.Result levelled = engine("LSM levelled", w);
            StorageSim.Result tiered = engine("LSM tiered", w);
            assertTrue(levelled.writeAmplification() < btree.writeAmplification(), w);
            assertTrue(tiered.writeAmplification() < levelled.writeAmplification(), w);
            // insert-only workload: no overwritten keys, so the LSM's space cost is small; the
            // B+ tree pays for half-full pages after random-key splits
            assertTrue(levelled.spaceAmplification() < btree.spaceAmplification(), w);
            assertTrue(tiered.pagesPerRange() > btree.pagesPerRange(), "a range scan merges every run: " + w);
            assertTrue(tiered.range()[2] > btree.range()[2], "range p99 on tiered: " + w);
            // Bloom filters leave about one data page to read, as in the B+ tree with cached inner
            // pages, so point reads cost about the same in all three engines.
            for (StorageSim.Result e : List.of(levelled, tiered)) {
                assertTrue(e.diskReadsPerPoint() < 1 && btree.diskReadsPerPoint() < 1, w);
                assertEquals(btree.point()[0], e.point()[0], 0.02, "point p50 (ms) of " + e.engine() + ": " + w);
                assertTrue(e.point()[2] < btree.range()[2], "point p99 of " + e.engine() + ": " + w);
            }
        }
    }

    @Test
    void everyExtraIndexCostsInsertThroughput() {
        List<IndexWriteSim.Result> w = R.writes();
        assertEquals(List.of(0, 3, 8), w.stream().map(IndexWriteSim.Result::indexes).toList());
        assertTrue(w.get(0).insertsPerSec() > 2 * w.get(1).insertsPerSec());
        assertTrue(w.get(1).insertsPerSec() > 2 * w.get(2).insertsPerSec());
        assertTrue(w.get(2).pageWritesPerInsert() > w.get(1).pageWritesPerInsert());
    }

    @Test
    void sixteenWritersKeepTheDiskBusyWhenIndexesMissTheCache() {
        // Reads and write-back of the inserts, as a share of what four channels can do: a disk model
        // that loses idle time between dependent reads cannot get near 1.
        for (IndexWriteSim.Result r : R.writes().subList(1, 3)) {
            double busy = r.insertsPerSec() * (r.diskReadsPerInsert() * DiskModel.READ_MICROS
                    + r.pageWritesPerInsert() * DiskModel.RANDOM_WRITE_MICROS) / (4 * 1e6);
            assertTrue(busy > 0.95 && busy < 1.02, r.indexes() + " indexes: " + busy);
        }
    }

    @Test
    void aLocalIndexScattersAGlobalIndexWritesAcrossShards() {
        ShardSim.Result local = shard(ShardSim.Index.LOCAL);
        ShardSim.Result sync = shard(ShardSim.Index.GLOBAL_SYNC);
        ShardSim.Result async = shard(ShardSim.Index.GLOBAL_ASYNC);
        assertEquals(16.0, local.shardsPerQuery());
        assertEquals(1.0, sync.shardsPerQuery());
        assertEquals(1.0, local.shardsPerInsert());
        assertTrue(sync.shardsPerInsert() > 1.8 && sync.crossShardInserts() > 0.9);
        assertTrue(local.queryMs()[2] > sync.queryMs()[2], "a local read waits for the slowest of 16 shards");
        assertEquals(0.0, sync.staleFollowUps());
        assertTrue(async.staleFollowUps() > 0.1, "async lag shows up as stale reads");
        assertTrue(async.insertMs()[0] < sync.insertMs()[0]);
    }
}
