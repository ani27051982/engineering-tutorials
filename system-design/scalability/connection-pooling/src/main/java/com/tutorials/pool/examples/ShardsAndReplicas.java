// Author: Animesh Kumar Dubey
package com.tutorials.pool.examples;

import static com.tutorials.pool.examples.Common.MS;
import static com.tutorials.pool.examples.Common.SEC;
import static com.tutorials.pool.examples.Common.f;
import static com.tutorials.pool.examples.Common.map;

import com.tutorials.pool.app.QueryRunner;
import com.tutorials.pool.core.Scheduler;
import com.tutorials.pool.core.Stats;
import com.tutorials.pool.core.Zipf;
import com.tutorials.pool.db.DatabaseServer;
import com.tutorials.pool.db.DbConfig;
import com.tutorials.pool.pool.PoolConfig;
import com.tutorials.pool.routing.ShardRouter;
import com.tutorials.pool.sim.Arrivals;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;

/**
 * Worked example 6: pools per shard and per replica. Read-your-writes when reads go to a
 * lagging replica; a hot shard and pool sizes re-divided by Little's law; moving slots to
 * rebalance.
 *
 * @author Animesh Kumar Dubey
 */
public final class ShardsAndReplicas {

    private ShardsAndReplicas() {
    }

    /** @return the golden data */
    public static Map<String, Object> run() {
        List<String> summary = new ArrayList<>();
        summary.add("4 shards, each a primary and a replica (lag 30 ms); one pool per shard and role, 8 each: "
                + "64 connections per instance, 1,920 for 30 instances (240 per server).");
        summary.add("Read-your-writes: 2,000 users/s each write an order, then read their orders 5 ms and 200 ms later:");
        summary.add(f("%-18s %8s %12s %14s %15s %8s", "read mode", "reads", "stale reads", "replica share",
                "primary fallback", "p99 ms"));
        List<Object> ryw = new ArrayList<>();
        for (ShardRouter.ReadMode mode : new ShardRouter.ReadMode[] {ShardRouter.ReadMode.REPLICA,
            ShardRouter.ReadMode.READ_YOUR_WRITES, ShardRouter.ReadMode.PRIMARY}) {
            Map<String, Object> r = readYourWrites(mode);
            ryw.add(r);
            summary.add(f("%-18s %8d %12d %13.1f%% %15d %8.2f", mode, r.get("reads"), r.get("staleReads"),
                    r.get("replicaSharePct"), r.get("primaryFallbacks"), r.get("readP99Ms")));
        }
        Map<String, Object> skew = skew();
        summary.add("Skew: 1,000 users with Zipf 1.1 popularity, 9,000 writes/s for 3 s, then pools re-sized from a "
                + "budget of 32 by Little's law, 3 s more:");
        summary.add(f("%-6s %12s %12s %16s %12s %16s", "shard", "share", "pool before", "wait p99 before",
                "pool after", "wait p99 after"));
        for (Object o : (List<?>) skew.get("shards")) {
            Map<?, ?> sh = (Map<?, ?>) o;
            summary.add(f("%-6s %11.1f%% %12s %16.2f %12s %16.2f", sh.get("shard"), sh.get("sharePct"),
                    sh.get("poolBefore"), sh.get("waitP99BeforeMs"), sh.get("poolAfter"), sh.get("waitP99AfterMs")));
        }
        Map<?, ?> rb = (Map<?, ?>) skew.get("rebalance");
        summary.add(f("Rebalance: moved %s slots (%s keys) off the hottest shard; slots per shard %s -> %s; "
                + "%s of %s users who wrote found their rows after the move.", rb.get("slotsMoved"), rb.get("keysMoved"),
                rb.get("slotsBefore"), rb.get("slotsAfter"), rb.get("readsFound"), rb.get("readsAfterMove")));
        return map("scenario", "shards_and_replicas", "readYourWrites", ryw, "skew", skew, "summary", summary);
    }

    private static ShardRouter cluster(Scheduler s, ShardRouter.ReadMode mode, int poolSize) {
        ShardRouter router = new ShardRouter(64, mode);
        for (int i = 0; i < 4; i++) {
            int id = i;
            DatabaseServer primary = Common.db(s, c -> c.name = "s" + id + "-primary");
            DbConfig rc = new DbConfig();
            rc.name = "s" + id + "-replica";
            DatabaseServer replica = primary.addReplica(rc, 30 * MS);
            PoolConfig pc = PoolConfig.fixed("x", poolSize);
            pc.seed = 400 + i;
            router.addShard(primary, replica, pc, pc, new QueryRunner.Options(), l -> { });
        }
        router.assignEvenly();
        return router;
    }

    static Map<String, Object> readYourWrites(ShardRouter.ReadMode mode) {
        Scheduler s = new Scheduler();
        SplittableRandom rnd = new SplittableRandom(141);
        ShardRouter router = cluster(s, mode, 8);
        Stats.Samples reads = new Stats.Samples();
        long[] count = new long[1];
        Arrivals.poisson(s, rnd, SEC, 4 * SEC, t -> 2_000, seq -> {
            String user = "user-" + seq;
            router.write(user, "order-" + seq, "req-" + seq, "OrderService.place", w -> {
                if (!w.ok()) {
                    return;
                }
                for (long delay : new long[] {5 * MS, 200 * MS}) {
                    s.schedule(delay, () -> {
                        long start = s.now();
                        router.read(user, "req-" + seq + "-r", "OrderService.list", r -> {
                            count[0]++;
                            if (r.outcome().ok()) {
                                reads.add(s.now() - start);
                            }
                        });
                    });
                }
            });
        });
        s.runUntil(6 * SEC);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("mode", mode.name());
        m.put("reads", count[0]);
        m.put("staleReads", router.staleReads());
        m.put("replicaSharePct", Stats.round(100.0 * router.replicaReads() / Math.max(1, count[0]), 1));
        m.put("primaryFallbacks", router.primaryFallbacks());
        m.put("readP99Ms", reads.ms(0.99));
        return m;
    }

    static Map<String, Object> skew() {
        Scheduler s = new Scheduler();
        SplittableRandom rnd = new SplittableRandom(151);
        ShardRouter router = cluster(s, ShardRouter.ReadMode.READ_YOUR_WRITES, 8);
        Zipf zipf = new Zipf(1_000, 1.1);
        int n = router.shards().size();
        List<Stats.Samples> before = new ArrayList<>();
        List<Stats.Samples> after = new ArrayList<>();
        long[] perShard = new long[n];
        java.util.Set<String> wrote = new java.util.TreeSet<>();
        for (int i = 0; i < n; i++) {
            before.add(new Stats.Samples());
            after.add(new Stats.Samples());
        }
        Arrivals.poisson(s, rnd, SEC, 7 * SEC, t -> 9_000, seq -> {
            String user = "user-" + zipf.next(rnd);
            int shard = router.shardFor(user).id();
            long start = s.now();
            router.write(user, "o" + seq, "req-" + seq, "OrderService.place", o -> {
                if (o.ok()) {
                    wrote.add(user);
                }
                if (start < 4 * SEC) {
                    perShard[shard]++;
                    before.get(shard).add(o.waitMicros());
                } else if (start >= 4 * SEC + 500 * MS) {
                    after.get(shard).add(o.waitMicros());
                }
            });
        });
        s.runUntil(4 * SEC);
        int[] poolsBefore = new int[n];
        for (int i = 0; i < n; i++) {
            poolsBefore[i] = router.shards().get(i).primaryPool().maxSize();
        }
        Map<Integer, Integer> sizes = router.resizeByLittlesLaw(32);
        s.runUntil(8 * SEC);
        long total = 0;
        for (long c : perShard) {
            total += c;
        }
        List<Object> shards = new ArrayList<>();
        int hottest = 0;
        for (int i = 0; i < n; i++) {
            if (perShard[i] > perShard[hottest]) {
                hottest = i;
            }
            shards.add(map("shard", i, "sharePct", Stats.round(100.0 * perShard[i] / total, 1), "poolBefore",
                    poolsBefore[i], "waitP99BeforeMs", before.get(i).ms(0.99), "poolAfter", sizes.get(i),
                    "waitP99AfterMs", after.get(i).ms(0.99)));
        }
        // Rebalance: move half of the hottest shard's slots, one each to the other shards in turn.
        int[] slotsBefore = router.slotsPerShard();
        int moved = 0;
        long keys = 0;
        int target = 0;
        for (int slot = 0; slot < 64 && moved < slotsBefore[hottest] / 2; slot++) {
            if (router.shardFor(slotKey(slot)).id() != hottest) {
                continue;
            }
            target = (target + 1) % n == hottest ? (target + 2) % n : (target + 1) % n;
            keys += router.moveSlot(slot, target);
            moved++;
        }
        int[] slotsAfter = router.slotsPerShard();
        long[] found = new long[2];
        for (String user : wrote) {
            router.read(user, "check-" + user, "check", r -> {
                found[0]++;
                if (r.outcome().ok() && !((List<?>) r.outcome().result().value()).isEmpty()) {
                    found[1]++;
                }
            });
        }
        s.runUntil(10 * SEC);
        Map<String, Object> rebalance = map("slotsMoved", moved, "keysMoved", keys, "slotsBefore",
                java.util.Arrays.toString(slotsBefore), "slotsAfter", java.util.Arrays.toString(slotsAfter),
                "readsAfterMove", found[0], "readsFound", found[1]);
        return map("hottestShard", hottest, "shards", shards, "rebalance", rebalance);
    }

    /** A key that hashes to the given slot (searched once; used to ask the router who owns a slot). */
    private static String slotKey(int slot) {
        for (int i = 0; ; i++) {
            String k = "probe-" + i;
            if (com.tutorials.pool.core.Hashing.slot(k, 64) == slot) {
                return k;
            }
        }
    }
}
