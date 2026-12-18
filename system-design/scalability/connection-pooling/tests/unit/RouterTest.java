// Author: Animesh Kumar Dubey
package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static unit.Fixtures.MS;
import static unit.Fixtures.SEC;

import com.tutorials.pool.app.QueryRunner;
import com.tutorials.pool.core.Hashing;
import com.tutorials.pool.core.Scheduler;
import com.tutorials.pool.db.DatabaseServer;
import com.tutorials.pool.db.DbConfig;
import com.tutorials.pool.pool.PoolConfig;
import com.tutorials.pool.routing.ShardRouter;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Pools per shard and per replica: routing by hash slot, read-your-writes, moving a slot
 * and re-dividing a connection budget.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class RouterTest {

    static ShardRouter cluster(Scheduler s, int shards, ShardRouter.ReadMode mode) {
        ShardRouter r = new ShardRouter(64, mode);
        for (int i = 0; i < shards; i++) {
            int id = i;
            DatabaseServer p = Fixtures.db(s, c -> c.name = "s" + id + "-primary");
            DbConfig rc = new DbConfig();
            rc.name = "s" + id + "-replica";
            DatabaseServer rep = p.addReplica(rc, 30 * MS);
            PoolConfig pc = Fixtures.fixed(4);
            r.addShard(p, rep, pc, pc, new QueryRunner.Options(), l -> { });
        }
        r.assignEvenly();
        s.runUntil(s.now() + 100 * MS);
        return r;
    }

    private static ShardRouter.Read read(Scheduler s, ShardRouter r, String key, ShardRouter.ReadMode mode) {
        ShardRouter.Read[] out = new ShardRouter.Read[1];
        r.read(key, mode, "t", "test", x -> out[0] = x);
        s.runUntil(s.now() + 20 * MS);
        return out[0];
    }

    private static void write(Scheduler s, ShardRouter r, String key, String value) {
        r.write(key, value, "t", "test", o -> assertTrue(o.ok()));
        s.runUntil(s.now() + 10 * MS);
    }

    @Test
    void sameKeyAlwaysGoesToTheSameShardAndKeysSpread() {
        Scheduler s = new Scheduler();
        ShardRouter r = cluster(s, 4, ShardRouter.ReadMode.PRIMARY);
        int[] perShard = new int[4];
        for (int i = 0; i < 4_000; i++) {
            String k = "user-" + i;
            assertEquals(r.shardFor(k).id(), r.shardFor(k).id());
            perShard[r.shardFor(k).id()]++;
        }
        for (int n : perShard) {
            assertTrue(n > 800 && n < 1_200, "about a quarter each: " + java.util.Arrays.toString(perShard));
        }
        assertEquals(Hashing.slot("user-1", 64), Hashing.slot("user-1", 64));
    }

    @Test
    void replicaReadMissesTheUsersOwnWriteButReadYourWritesDoesNot() {
        Scheduler s = new Scheduler();
        ShardRouter r = cluster(s, 2, ShardRouter.ReadMode.READ_YOUR_WRITES);
        write(s, r, "u-1", "book");
        ShardRouter.Read replica = read(s, r, "u-1", ShardRouter.ReadMode.REPLICA);
        assertTrue(replica.stale());
        assertEquals(List.of(), replica.outcome().result().value());
        ShardRouter.Read ryw = read(s, r, "u-1", ShardRouter.ReadMode.READ_YOUR_WRITES);
        assertFalse(ryw.stale());
        assertEquals("primary", ryw.role());
        assertEquals(List.of("book"), ryw.outcome().result().value());
        s.runUntil(s.now() + 100 * MS); // the replica catches up
        ShardRouter.Read later = read(s, r, "u-1", ShardRouter.ReadMode.READ_YOUR_WRITES);
        assertEquals("replica", later.role());
        assertEquals(List.of("book"), later.outcome().result().value());
        assertEquals(1, r.staleReads());
        assertEquals(1, r.primaryFallbacks());
    }

    @Test
    void movingASlotMovesItsRowsAndKeepsReadsWorking() {
        Scheduler s = new Scheduler();
        ShardRouter r = cluster(s, 2, ShardRouter.ReadMode.READ_YOUR_WRITES);
        write(s, r, "u-7", "a");
        write(s, r, "u-7", "b");
        int from = r.shardFor("u-7").id();
        int slot = Hashing.slot("u-7", 64);
        assertTrue(r.moveSlot(slot, 1 - from) >= 1);
        assertNotEquals(from, r.shardFor("u-7").id());
        assertEquals(List.of("a", "b"), read(s, r, "u-7", ShardRouter.ReadMode.PRIMARY).outcome().result().value());
        assertEquals(List.of("a", "b"), read(s, r, "u-7", ShardRouter.ReadMode.REPLICA).outcome().result().value());
        assertEquals(33, r.slotsPerShard()[1 - from]);
    }

    @Test
    void littlesLawGivesTheBusyShardMoreOfTheBudget() {
        Scheduler s = new Scheduler();
        ShardRouter r = cluster(s, 2, ShardRouter.ReadMode.PRIMARY);
        String hot = "hot";
        String cold = null;
        for (int i = 0; cold == null; i++) {
            if (r.shardFor("k" + i).id() != r.shardFor(hot).id()) {
                cold = "k" + i;
            }
        }
        for (int i = 0; i < 90; i++) {
            write(s, r, hot, "x");
        }
        for (int i = 0; i < 10; i++) {
            write(s, r, cold, "x");
        }
        Map<Integer, Integer> sizes = r.resizeByLittlesLaw(20);
        assertEquals(18, sizes.get(r.shardFor(hot).id()));
        assertEquals(2, sizes.get(r.shardFor(cold).id()));
        assertEquals(18, r.shardFor(hot).primaryPool().maxSize());
        s.runUntil(s.now() + SEC);
    }
}
