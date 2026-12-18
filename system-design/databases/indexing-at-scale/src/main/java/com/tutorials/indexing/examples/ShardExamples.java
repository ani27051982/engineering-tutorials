package com.tutorials.indexing.examples;

import com.tutorials.indexing.shard.ShardedOrders;
import com.tutorials.indexing.shard.ShardedOrders.Config;
import com.tutorials.indexing.shard.ShardedOrders.GlobalMode;
import com.tutorials.indexing.support.Zipf;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;

/**
 * Example 4: a secondary index on {@code userId} for orders sharded by id over 16 shards. Local
 * (per-shard) vs global (sharded by user) indexes, read-your-writes and stale reads with an
 * asynchronous global index, the faults its update messages meet (reordering, duplicates, a
 * shard down) and the guards that make them harmless, growing the cluster, and a hot user.
 *
 * @author Animesh Kumar Dubey
 */
final class ShardExamples {

    private static final int ORDERS = 20_000;
    private static final int USERS = 2_000;

    private ShardExamples() {
    }

    private static ShardedOrders load(Config cfg) {
        ShardedOrders o = new ShardedOrders(cfg);
        SplittableRandom r = new SplittableRandom(21);
        for (int i = 0; i < ORDERS; i++) {
            o.insert(1 + r.nextInt(USERS), 100 + r.nextInt(100_000), 0);
        }
        o.deliver(Long.MAX_VALUE / 4);
        return o;
    }

    static Object secondaryIndexesSharded() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("localVsGlobal", localVsGlobal());
        m.put("staleRead", staleRead());
        m.put("reorderedUpdates", reordered());
        m.put("recheckOnFetch", recheck());
        m.put("duplicateMessages", duplicates());
        m.put("indexShardDown", shardDown());
        m.put("growTo20Shards", grow());
        m.put("hotUser", hotUser());
        return m;
    }

    private static Object localVsGlobal() {
        ShardedOrders sync = load(Config.defaults(GlobalMode.SYNC));
        ShardedOrders async = load(Config.defaults(GlobalMode.ASYNC));
        long user = 42;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("user", user);
        m.put("orders", sync.truth(user).size());
        m.put("indexShardOfUser", sync.map().shardOf(user));
        ShardedOrders.QueryResult local = sync.queryLocal(user, false);
        ShardedOrders.QueryResult global = sync.queryGlobal(user, false);
        ShardedOrders.QueryResult covering = sync.queryGlobal(user, true);
        m.put("shardsAskedLocal", local.shardsTouched().size());
        m.put("shardsAskedGlobalWithRowFetch", global.shardsTouched().size());
        m.put("shardsAskedGlobalCovering", covering.shardsTouched().size());
        m.put("sameRows", local.rows().equals(global.rows()));
        ShardedOrders.WriteResult ws = sync.insert(user, 500, 1);
        ShardedOrders.WriteResult wa = async.insert(user, 500, 1);
        m.put("shardsWrittenLocal", 1);
        m.put("shardsWrittenGlobalSync", ws.shards().size());
        m.put("shardsWrittenGlobalAsync", wa.shards().size());
        m.put("crossShardShareOfInsertsGlobalSync", round(sync.crossShardWrites() / (double) sync.rows(), 3));
        return m;
    }

    private static Object staleRead() {
        ShardedOrders o = load(Config.defaults(GlobalMode.ASYNC));
        long user = 42;
        long t0 = 1_000_000;
        ShardedOrders.WriteResult w = o.insert(user, 777, t0);
        List<Object> reads = new ArrayList<>();
        for (long after : new long[] {1_000, 5_000, 20_000}) {
            long now = t0 + after;
            o.deliver(now);
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("msAfterWrite", after / 1000.0);
            r.put("localIndexSeesIt", o.queryLocal(user, false).rows().stream().anyMatch(x -> x.id() == w.id()));
            r.put("globalIndexSeesIt", o.queryGlobal(user, true).rows().stream().anyMatch(x -> x.id() == w.id()));
            r.put("pendingIndexUpdates", o.pending());
            reads.add(r);
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("lagMinMs", o.config().lagMicros() / 1000.0);
        m.put("lagMaxMs", (o.config().lagMicros() + o.config().jitterMicros()) / 1000.0);
        m.put("reads", reads);
        return m;
    }

    /** 2,000 orders each moved to two other users 1 ms apart; messages take 0 to 10 ms. */
    private static Map<String, Object> moveTwice(Config cfg) {
        ShardedOrders o = load(cfg);
        SplittableRandom r = new SplittableRandom(22);
        long now = 1_000_000;
        for (int i = 0; i < 2_000; i++) {
            long id = 1 + r.nextInt(ORDERS);
            o.updateUser(id, 1 + r.nextInt(USERS), now);
            o.updateUser(id, 1 + r.nextInt(USERS), now + 1_000);
            now += 2_000;
            o.deliver(now);
        }
        o.deliver(Long.MAX_VALUE / 4);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("versionGuard", cfg.versioned());
        m.put("staleMessagesIgnored", o.staleIgnored());
        m.put("ghostEntries", o.ghostEntries());
        m.put("missingEntries", o.missingEntries());
        return m;
    }

    private static Object reordered() {
        Config base = Config.defaults(GlobalMode.ASYNC).withMessages(0, 10_000, 0);
        List<Object> out = new ArrayList<>();
        out.add(moveTwice(base.withSafety(false, true)));
        out.add(moveTwice(base));
        return out;
    }

    private static Object recheck() {
        List<Object> out = new ArrayList<>();
        for (boolean on : new boolean[] {false, true}) {
            ShardedOrders o = load(Config.defaults(GlobalMode.ASYNC).withSafety(true, on));
            SplittableRandom r = new SplittableRandom(23);
            long now = 1_000_000;
            long wrongRows = 0;
            long dropped = 0;
            for (int i = 0; i < 1_000; i++) {
                long id = 1 + r.nextInt(ORDERS);
                long oldUser = o.row(id).userId();
                o.updateUser(id, 1 + r.nextInt(USERS), now);
                // the old owner lists their orders 1 ms later, before the index heard of the move
                ShardedOrders.QueryResult q = o.queryGlobal(oldUser, false);
                wrongRows += q.rows().stream().filter(x -> x.userId() != oldUser).count();
                dropped += q.recheckDropped();
                now += 20_000;
                o.deliver(now);
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("recheck", on);
            m.put("queries", 1_000);
            m.put("rowsOfAnotherUserReturned", wrongRows);
            m.put("staleEntriesDroppedByRecheck", dropped);
            out.add(m);
        }
        return out;
    }

    private static Object duplicates() {
        ShardedOrders o = load(Config.defaults(GlobalMode.ASYNC).withMessages(2_000, 10_000, 0.2));
        SplittableRandom r = new SplittableRandom(24);
        long now = 1_000_000;
        for (int i = 0; i < 2_000; i++) {
            o.updateUser(1 + r.nextInt(ORDERS), 1 + r.nextInt(USERS), now);
            now += 1_000;
            o.deliver(now);
        }
        o.deliver(Long.MAX_VALUE / 4);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("duplicateRate", 0.2);
        m.put("duplicatesDelivered", o.duplicates());
        m.put("staleMessagesIgnored", o.staleIgnored());
        m.put("ghostEntries", o.ghostEntries());
        m.put("missingEntries", o.missingEntries());
        return m;
    }

    private static Object shardDown() {
        Map<String, Object> m = new LinkedHashMap<>();
        for (GlobalMode mode : GlobalMode.values()) {
            ShardedOrders o = load(Config.defaults(mode));
            o.setDown(3, true);
            SplittableRandom r = new SplittableRandom(26);
            long now = 1_000_000;
            int ok = 0;
            int failed = 0;
            for (int i = 0; i < 1_000; i++) {
                ShardedOrders.WriteResult w = o.insert(1 + r.nextInt(USERS), 100 + i, now);
                if (w.ok()) {
                    ok++;
                } else {
                    failed++;
                }
                now += 100;
                o.deliver(now);
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("downShard", 3);
            row.put("downForMs", 100);
            row.put("inserts", 1_000);
            row.put("writesAcknowledged", ok);
            row.put("writesRefused", failed);
            row.put("pendingWhileDown", o.pending());
            o.setDown(3, false);
            o.deliver(now + 1_000_000);
            row.put("retries", o.retries());
            row.put("pendingAfterRecovery", o.pending());
            row.put("missingEntriesAfterRecovery", o.missingEntries());
            m.put(mode == GlobalMode.SYNC ? "globalSync" : "globalAsync", row);
        }
        return m;
    }

    private static Object grow() {
        ShardedOrders o = load(Config.defaults(GlobalMode.SYNC));
        ShardedOrders.GrowResult g = o.grow(20);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("slots", o.config().slots());
        m.put("slotsMoved", g.slotsMoved());
        m.put("rows", g.rows());
        m.put("rowsMoved", g.rowsMoved());
        m.put("globalEntriesMoved", g.globalEntriesMoved());
        m.put("hashModNWouldMove", g.modNWouldMove());
        m.put("sameAnswersAfterGrow", o.queryLocal(42, false).rows().equals(o.queryGlobal(42, false).rows())
                && o.missingEntries() == 0 && o.ghostEntries() == 0);
        return m;
    }

    private static Object hotUser() {
        List<Object> out = new ArrayList<>();
        for (String kind : List.of("local", "global")) {
            ShardedOrders o = load(Config.defaults(GlobalMode.SYNC));
            long[] before = o.requestsPerShard().clone();
            Zipf z = new Zipf(USERS, 1.1);
            SplittableRandom r = new SplittableRandom(25);
            for (int i = 0; i < 10_000; i++) {
                long user = z.next(r);
                if (kind.equals("local")) {
                    o.queryLocal(user, false);
                } else {
                    o.queryGlobal(user, true);
                }
            }
            long[] after = o.requestsPerShard();
            long total = 0;
            long max = 0;
            for (int s = 0; s < after.length; s++) {
                total += after[s] - before[s];
                max = Math.max(max, after[s] - before[s]);
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("index", kind);
            m.put("queries", 10_000);
            m.put("shardRequests", total);
            m.put("hottestShardRequests", max);
            m.put("hottestShardShare", round(max / (double) total, 3));
            m.put("evenShare", round(1.0 / after.length, 3));
            out.add(m);
        }
        return out;
    }

    private static double round(double v, int places) {
        return StorageExamples.round(v, places);
    }
}
