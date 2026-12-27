package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.indexing.shard.ShardMap;
import com.tutorials.indexing.shard.ShardedOrders;
import com.tutorials.indexing.shard.ShardedOrders.Config;
import com.tutorials.indexing.shard.ShardedOrders.GlobalMode;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Local and global secondary indexes on a sharded table: routing and growth, read-your-writes
 * for local and synchronous global indexes, and the eventual consistency of an asynchronous one,
 * including its anomaly (a stale index read) and the guards against reordered and duplicated
 * messages.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ShardedOrdersTest {

    private static ShardedOrders load(Config cfg, int orders, int users) {
        ShardedOrders o = new ShardedOrders(cfg);
        SplittableRandom r = new SplittableRandom(1);
        for (int i = 0; i < orders; i++) {
            o.insert(1 + r.nextInt(users), 100, 0);
        }
        o.deliver(Long.MAX_VALUE / 4);
        return o;
    }

    @Test
    void growingMovesOnlyTheSlotsTheNewShardsTake() {
        ShardMap m = new ShardMap(16, 256);
        int[] before = new int[256];
        for (int s = 0; s < 256; s++) {
            before[s] = m.ownerOf(s);
        }
        List<ShardMap.Move> moves = m.grow(20);
        assertEquals(48, moves.size(), "256 slots / 20 shards: 12 or 13 each, 4 new shards take about 51");
        Set<Integer> moved = new HashSet<>();
        for (ShardMap.Move mv : moves) {
            moved.add(mv.slot());
            assertTrue(mv.to() >= 16, "moves only go to new shards");
        }
        for (int s = 0; s < 256; s++) {
            if (!moved.contains(s)) {
                assertEquals(before[s], m.ownerOf(s));
            }
        }
        int[] perShard = new int[20];
        for (int s = 0; s < 256; s++) {
            perShard[m.ownerOf(s)]++;
        }
        for (int c : perShard) {
            assertTrue(c == 12 || c == 13 || c == 16, "balanced: " + c);
        }
    }

    @Test
    void localIndexAsksEveryShardGlobalAsksOne() {
        ShardedOrders o = load(Config.defaults(GlobalMode.SYNC), 5_000, 500);
        ShardedOrders.QueryResult local = o.queryLocal(7, false);
        ShardedOrders.QueryResult covering = o.queryGlobal(7, true);
        assertEquals(16, local.shardsTouched().size());
        assertEquals(1, covering.shardsTouched().size());
        assertEquals(o.truth(7), local.rows());
        assertEquals(o.truth(7).stream().map(ShardedOrders.Order::id).toList(),
                covering.rows().stream().map(ShardedOrders.Order::id).toList());
    }

    @ParameterizedTest
    @EnumSource(GlobalMode.class)
    void afterEveryMessageIsDeliveredBothIndexesMatchTheRows(GlobalMode mode) {
        ShardedOrders o = load(Config.defaults(mode).withMessages(1_000, 20_000, 0.1), 3_000, 300);
        SplittableRandom r = new SplittableRandom(2);
        long now = 1_000;
        for (int i = 0; i < 3_000; i++) {
            if (r.nextBoolean()) {
                o.insert(1 + r.nextInt(300), 5, now);
            } else {
                o.updateUser(1 + r.nextInt(3_000), 1 + r.nextInt(300), now);
            }
            now += 500;
            o.deliver(now);
        }
        o.deliver(Long.MAX_VALUE / 4);
        assertEquals(0, o.ghostEntries());
        assertEquals(0, o.missingEntries());
        for (long u = 1; u <= 300; u += 13) {
            assertEquals(o.truth(u), o.queryLocal(u, false).rows());
            assertEquals(o.truth(u), o.queryGlobal(u, false).rows());
        }
    }

    @Test
    void anAsyncGlobalIndexMissesAWriteUntilTheLagHasPassedAndTheSyncOneNever() {
        ShardedOrders async = load(Config.defaults(GlobalMode.ASYNC).withMessages(5_000, 0, 0), 1_000, 100);
        ShardedOrders sync = load(Config.defaults(GlobalMode.SYNC), 1_000, 100);
        long id = async.insert(42, 1, 10_000).id();
        sync.insert(42, 1, 10_000);
        async.deliver(14_999);
        assertFalse(async.queryGlobal(42, true).rows().stream().anyMatch(x -> x.id() == id), "stale index read");
        assertTrue(async.queryLocal(42, false).rows().stream().anyMatch(x -> x.id() == id), "local is current");
        assertTrue(sync.queryGlobal(42, true).rows().stream().anyMatch(x -> x.id() == id), "sync is current");
        assertEquals(1, async.pending());
        async.deliver(15_000);
        assertTrue(async.queryGlobal(42, true).rows().stream().anyMatch(x -> x.id() == id));
        assertEquals(5_000, async.maxLagMicros());
    }

    @Test
    void aSyncWriteNeedsBothShardsAndAnAsyncOneOnlyItsHome() {
        ShardedOrders sync = load(Config.defaults(GlobalMode.SYNC), 100, 10);
        ShardedOrders async = load(Config.defaults(GlobalMode.ASYNC), 100, 10);
        int indexShard = sync.map().shardOf(5);
        sync.setDown(indexShard, true);
        async.setDown(indexShard, true);
        int syncOk = 0;
        int asyncOk = 0;
        for (int i = 0; i < 50; i++) {
            if (sync.insert(5, 1, 1_000).ok()) {
                syncOk++;
            }
            if (async.insert(5, 1, 1_000).ok()) {
                asyncOk++;
            }
        }
        assertEquals(0, syncOk, "every write of user 5 needs index shard " + indexShard);
        assertTrue(asyncOk > 40, "only writes whose home is the down shard fail: " + asyncOk);
        async.deliver(100_000);
        assertTrue(async.retries() > 0);
        assertEquals(asyncOk, async.pending());
        async.setDown(indexShard, false);
        async.deliver(Long.MAX_VALUE / 4);
        assertEquals(0, async.missingEntries());
    }

    @Test
    void growingKeepsEveryAnswerAndMovesFarFewerRowsThanModN() {
        ShardedOrders o = load(Config.defaults(GlobalMode.SYNC), 10_000, 1_000);
        ShardedOrders.GrowResult g = o.grow(20);
        assertTrue(g.rowsMoved() < g.rows() / 4);
        assertTrue(g.modNWouldMove() > g.rows() * 3 / 4);
        assertEquals(0, o.ghostEntries());
        assertEquals(0, o.missingEntries());
        for (long u = 1; u <= 1_000; u += 37) {
            assertEquals(o.truth(u), o.queryLocal(u, false).rows());
            assertEquals(o.truth(u), o.queryGlobal(u, false).rows());
        }
        assertEquals(20, o.queryLocal(1, false).shardsTouched().size());
    }

    @Test
    void aRefusedInsertStillUsesUpItsId() {
        ShardedOrders o = new ShardedOrders(Config.defaults(GlobalMode.ASYNC));
        int home = o.map().shardOf(1);
        o.setDown(home, true);
        assertFalse(o.insert(1, 1, 0).ok());
        ShardedOrders.WriteResult next = o.insert(1, 1, 0);
        assertEquals(2, next.id());
        assertNotNull(next);
    }

    @Test
    void growingLeavesEveryShardWithFloorOrCeilSlots() {
        for (int[] g : new int[][] {{16, 20}, {2, 7}, {16, 90}, {1, 3}, {5, 256}, {7, 7}}) {
            ShardMap m = new ShardMap(g[0], 256);
            int[] before = new int[256];
            for (int s = 0; s < 256; s++) {
                before[s] = m.ownerOf(s);
            }
            List<ShardMap.Move> moves = m.grow(g[1]);
            int[] perShard = new int[g[1]];
            int changed = 0;
            for (int s = 0; s < 256; s++) {
                perShard[m.ownerOf(s)]++;
                changed += m.ownerOf(s) == before[s] ? 0 : 1;
            }
            for (int c : perShard) {
                assertTrue(c == 256 / g[1] || c == (256 + g[1] - 1) / g[1], g[0] + " to " + g[1] + " shards: " + c);
            }
            assertEquals(moves.size(), changed, "no slot moves twice");
        }
    }
}
