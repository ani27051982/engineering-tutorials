package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.indexing.btree.BPlusTree;
import com.tutorials.indexing.btree.Key;
import com.tutorials.indexing.lsm.LsmTree;
import com.tutorials.indexing.planner.CostModel;
import com.tutorials.indexing.planner.Planner;
import com.tutorials.indexing.planner.Query;
import com.tutorials.indexing.planner.Statistics;
import com.tutorials.indexing.shard.ShardedOrders;
import com.tutorials.indexing.shard.ShardedOrders.Config;
import com.tutorials.indexing.shard.ShardedOrders.GlobalMode;
import com.tutorials.indexing.sim.DiskModel;
import com.tutorials.indexing.storage.BufferPool;
import com.tutorials.indexing.storage.PageStore;
import com.tutorials.indexing.table.IndexBuild;
import com.tutorials.indexing.table.IndexDef;
import com.tutorials.indexing.table.RowGenerator;
import com.tutorials.indexing.table.Table;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Every indexing bug the lesson talks about (and the ones found while writing it), reproduced
 * step by step, each next to its fix. The test name says what goes wrong without the fix.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class BugRegressionTest {

    private static Table orders(int rows, int users, int pool, long seed, double fill, double merge) {
        Table t = new Table("orders", new BufferPool(new PageStore(4096), pool), fill, merge);
        RowGenerator g = new RowGenerator(seed, users);
        for (int i = 0; i < rows; i++) {
            t.insert(g.next(t.nextId()));
        }
        return t;
    }

    private static Table orders(int rows, long seed) {
        return orders(rows, rows / 10, 1 << 16, seed, 0.9, 0.0);
    }

    /** Builds online while inserting and deleting between batches; returns verifyIndex. */
    private static String buildOnlineUnderWrites(boolean catchUp) {
        Table t = orders(10_000, 1);
        RowGenerator g = new RowGenerator(2, 1_000);
        SplittableRandom r = new SplittableRandom(3);
        IndexDef def = IndexDef.on("orders_seller_status", "sellerId", "status");
        IndexBuild build = t.startOnlineBuild(def, 1_000, catchUp);
        while (build.phase() != IndexBuild.Phase.READY) {
            build.step();
            for (int i = 0; i < 50; i++) {
                t.insert(g.next(t.nextId()));
                t.delete(1 + r.nextInt((int) (t.nextId() - 1)));
            }
        }
        return t.verifyIndex(def.name());
    }

    @Test
    void bugOnlineBuildWithoutCatchUpMissesConcurrentWrites() {
        String broken = buildOnlineUnderWrites(false);
        assertNotNull(broken, "rows written during the backfill are missing or deleted rows linger");
        assertNull(buildOnlineUnderWrites(true));
    }

    @Test
    void bugPlannerWithoutStatisticsUsesAnIndexForAValueMostRowsHave() {
        Table t = orders(20_000, 4);
        t.createIndex(IndexDef.on("orders_status", "status"));
        Query paid = Query.where("status", 0); // about 70% of orders are paid
        String guessed = Planner.plan(paid, t, Statistics.none(t), CostModel.postgres()).chosen().kind().label();
        String analyzed = Planner.plan(paid, t, Statistics.analyze(t, 3_000, 1), CostModel.postgres())
                .chosen().kind().label();
        assertEquals("IndexScan", guessed, "the default 0.5% equality guess makes the index look selective");
        assertEquals("SeqScan", analyzed);
    }

    private static ShardedOrders loadSharded(Config cfg, int orders, int users) {
        ShardedOrders o = new ShardedOrders(cfg);
        SplittableRandom r = new SplittableRandom(21);
        for (int i = 0; i < orders; i++) {
            o.insert(1 + r.nextInt(users), 100 + r.nextInt(100_000), 0);
        }
        o.deliver(Long.MAX_VALUE / 4);
        return o;
    }

    private static long ghostsAfterReorderedMoves(boolean versionGuard) {
        Config cfg = Config.defaults(GlobalMode.ASYNC).withMessages(0, 10_000, 0).withSafety(versionGuard, true);
        ShardedOrders o = loadSharded(cfg, 5_000, 500);
        SplittableRandom r = new SplittableRandom(22);
        long now = 1_000_000;
        for (int i = 0; i < 500; i++) {
            long id = 1 + r.nextInt(5_000);
            o.updateUser(id, 1 + r.nextInt(500), now);
            o.updateUser(id, 1 + r.nextInt(500), now + 1_000);
            now += 2_000;
            o.deliver(now);
        }
        o.deliver(Long.MAX_VALUE / 4);
        return o.ghostEntries() + o.missingEntries();
    }

    @Test
    void bugAsyncGlobalIndexWithoutVersionsKeepsGhostEntriesAfterReorderedUpdates() {
        assertTrue(ghostsAfterReorderedMoves(false) > 0, "an old message applied after a newer one wins");
        assertEquals(0, ghostsAfterReorderedMoves(true));
    }

    private static long wrongRowsReturned(boolean recheck) {
        ShardedOrders o = loadSharded(Config.defaults(GlobalMode.ASYNC).withSafety(true, recheck), 5_000, 500);
        SplittableRandom r = new SplittableRandom(23);
        long now = 1_000_000;
        long wrong = 0;
        for (int i = 0; i < 200; i++) {
            long id = 1 + r.nextInt(5_000);
            long oldUser = o.row(id).userId();
            o.updateUser(id, 1 + r.nextInt(500), now);
            wrong += o.queryGlobal(oldUser, false).rows().stream().filter(x -> x.userId() != oldUser).count();
            now += 20_000;
            o.deliver(now);
        }
        return wrong;
    }

    @Test
    void bugReadingAGlobalIndexWithoutRecheckReturnsRowsOfAnotherUser() {
        assertTrue(wrongRowsReturned(false) > 0, "the stale entry still points at the moved row");
        assertEquals(0, wrongRowsReturned(true));
    }

    @Test
    void bugGrowMovingLiveTreeMapEntriesLostGlobalIndexEntries() {
        // TreeMap reuses its Entry objects on remove, so moving entries while iterating a live
        // view lost about 400 of them; grow now copies the entries before removing them.
        ShardedOrders o = loadSharded(Config.defaults(GlobalMode.SYNC), 20_000, 2_000);
        o.grow(20);
        assertEquals(20, o.shardCount());
        assertEquals(0, o.missingEntries());
        assertEquals(0, o.ghostEntries());
        for (long user = 1; user <= 2_000; user += 97) {
            assertEquals(o.truth(user), o.queryGlobal(user, false).rows(), "user " + user);
        }
    }

    @Test
    void bugARefusedInsertReusedItsIdAndBlockedEveryLaterInsert() {
        // The row's home shard comes from its id: when a refused insert kept its id, every retry
        // went to the same down shard. A refused insert now uses up its id, like a sequence.
        ShardedOrders o = new ShardedOrders(Config.defaults(GlobalMode.SYNC));
        o.setDown(3, true);
        SplittableRandom r = new SplittableRandom(5);
        int ok = 0;
        int refused = 0;
        Set<Long> ids = new HashSet<>();
        for (int i = 0; i < 400; i++) {
            ShardedOrders.WriteResult w = o.insert(1 + r.nextInt(1_000), 100, i * 100L);
            if (w.ok()) {
                ok++;
                assertTrue(ids.add(w.id()), "ids are never reused");
            } else {
                refused++;
            }
        }
        assertTrue(refused > 0);
        assertTrue(ok > 300, "only writes that need shard 3 are refused: " + ok);
    }

    @Test
    void bugLsmWithoutWalLosesTheMemtableOnACrash() {
        for (boolean wal : new boolean[] {false, true}) {
            LsmTree t = new LsmTree(LsmTree.Config.leveled("w", 16, 84, 1_000).withWal(wal),
                    new BufferPool(new PageStore(4096), 64));
            for (int i = 0; i < 2_500; i++) {
                t.put(Key.of(i), i);
            }
            int lost = t.crash();
            assertEquals(wal ? 0 : 500, lost, "2,500 writes: two flushed memtables and 500 only in memory");
            assertEquals(wal ? 1 : null, t.get(Key.of(2_001)) == null ? null : 1);
        }
    }

    @Test
    void bugLsmScanWithNoLimitOverflowedItsMergeCapAndStoppedEarly() {
        // limit * 2 + 16 overflowed for Integer.MAX_VALUE, so a scan "without a limit" returned
        // 14 keys; and a range full of tombstones could end a limited scan early.
        LsmTree t = new LsmTree(LsmTree.Config.tiered("s", 16, 84, 200), new BufferPool(new PageStore(4096), 256));
        for (int i = 0; i < 5_000; i++) {
            t.put(Key.of(i), i);
        }
        for (int i = 1_000; i < 2_000; i++) {
            t.delete(Key.of(i));
        }
        List<Long> all = new ArrayList<>();
        t.scan(Key.of(0), Key.of(4_999), Integer.MAX_VALUE, (k, v) -> all.add(k.part(0)));
        assertEquals(4_000, all.size());
        List<Long> ten = new ArrayList<>();
        t.scan(Key.of(990), Key.of(4_999), 20, (k, v) -> ten.add(k.part(0)));
        assertEquals(20, ten.size(), "1,000 tombstones in the range must not end the scan");
        assertEquals(990L, ten.get(0));
        assertEquals(2_000L, ten.get(10));
    }

    private static BPlusTree.Stats sequentialInserts(boolean appendSplit) {
        BPlusTree t = new BPlusTree(BPlusTree.Config.of("i", 16, 84).withAppendSplit(appendSplit),
                new BufferPool(new PageStore(4096), 1 << 16));
        for (int i = 0; i < 20_000; i++) {
            t.put(Key.of(i), (long) i);
        }
        assertNull(t.check());
        return t.stats();
    }

    @Test
    void bugNoAppendSplitLeavesSequentialLeavesHalfEmpty() {
        assertTrue(sequentialInserts(false).leafFill() < 0.6, "a 50/50 split never fills the left page again");
        assertTrue(sequentialInserts(true).leafFill() > 0.85);
    }

    @Test
    void bugMergingOnlyEmptyPagesBloatsTheIndexAfterDeletes() {
        long[] leaves = new long[2];
        for (int i = 0; i < 2; i++) {
            Table t = orders(30_000, 3_000, 1 << 16, 13, 0.9, i == 0 ? 0.0 : 0.4);
            t.createIndex(IndexDef.on("orders_amount", "amount"));
            SplittableRandom r = new SplittableRandom(14);
            for (long id = 1; id <= 30_000; id++) {
                if (r.nextInt(10) != 0) {
                    t.delete(id);
                }
            }
            leaves[i] = t.index("orders_amount").tree().stats().leafPages();
            assertNull(t.verifyIndex("orders_amount"));
            if (i == 0) {
                t.rebuild("orders_amount");
                assertTrue(t.index("orders_amount").tree().stats().leafPages() < leaves[0] / 5,
                        "REINDEX packs the survivors");
            }
        }
        assertTrue(leaves[0] > 3 * leaves[1], "pages at 10% fill stay allocated: " + leaves[0] + " vs " + leaves[1]);
    }

    @Test
    void bugOneRangeScanBlockedEveryDiskChannel() {
        // Each of a scan's dependent reads was booked on the next free channel until its own end, so
        // the time before it was lost there: all four channels were taken while three stood idle.
        DiskModel disk = new DiskModel(4, 200_000);
        assertEquals(8 * DiskModel.READ_MICROS, disk.read(0, 8), "eight dependent reads, one after the other");
        for (int i = 0; i < 3; i++) {
            assertEquals(DiskModel.READ_MICROS, disk.read(0, 1), "point read " + i + " finds an idle channel");
        }
        assertEquals(2 * DiskModel.READ_MICROS, disk.read(0, 1), "the next one queues behind a point read");
    }

    @Test
    void bugAGlobalIndexReadLeftOutTheRowsOfADownShard() {
        ShardedOrders o = loadSharded(Config.defaults(GlobalMode.SYNC), 5_000, 100);
        long user = 7;
        int indexShard = o.map().shardOf(user);
        int rowShard = o.truth(user).stream().mapToInt(x -> o.map().shardOf(x.id())).filter(s -> s != indexShard)
                .findFirst().orElseThrow();
        o.setDown(rowShard, true);
        ShardedOrders.QueryResult r = o.queryGlobal(user, false);
        assertEquals("shard " + rowShard + " is down", r.error(), "not a short answer that looks complete");
        assertTrue(r.partial());
        assertNull(o.queryGlobal(user, true).error(), "a covering read needs only the index shard");
        o.setDown(rowShard, false);
        assertEquals(o.truth(user), o.queryGlobal(user, false).rows());
    }
}
