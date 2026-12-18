package com.tutorials.indexing.sim;

import com.tutorials.indexing.metrics.LatencyHistogram;
import com.tutorials.indexing.shard.ShardMap;
import com.tutorials.indexing.shard.ShardedOrders;
import com.tutorials.indexing.shard.ShardedOrders.GlobalMode;
import com.tutorials.indexing.support.Zipf;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.SplittableRandom;

/**
 * Local vs global secondary indexes on a 16-shard {@code orders} table, queried by user.
 *
 * <p>160,000 orders of 20,000 users are loaded first. Then, for 5 seconds of virtual time:
 * 1,000 inserts per second (random users), 3,000 queries per second for Zipf(0.8) users (a few
 * users are read far more than others), and one read-your-own-write query 5 ms after every
 * insert, for the user who just ordered (the "my orders" page after checkout).
 *
 * <p>Each shard request takes 300 us plus an exponential 200 us, and 1% of requests take 5 ms
 * more (a GC pause, a busy disk). A local-index query asks all 16 shards and waits for the
 * slowest, plus 0.1 ms to merge. A global-index query asks the user's index shard; covering
 * (the index entry holds the amount) it stops there, otherwise it fetches the rows from their
 * shards in parallel. A synchronous global index write is a two-phase commit to the row shard and
 * the index shard (two rounds); an asynchronous one writes the row and an outbox message, and the
 * index shard applies it 2 to 12 ms later.
 *
 * @author Animesh Kumar Dubey
 */
public final class ShardSim {

    /** Shards. */
    public static final int SHARDS = 16;
    /** Users. */
    public static final int USERS = 20_000;
    /** Orders loaded before the run. */
    public static final int PREFILL = 160_000;
    /** Inserts per second. */
    public static final int INSERTS_PER_SEC = 1_000;
    /** Queries per second for Zipf users (follow-up reads come on top). */
    public static final int QUERIES_PER_SEC = 3_000;
    /** Virtual seconds. */
    public static final int SECONDS = 5;
    /** Delay between an insert and the same user's follow-up read. */
    public static final long FOLLOW_UP_MICROS = 5_000;
    /** Base latency of one shard request. */
    public static final long SHARD_BASE_MICROS = 300;
    /** Mean of the exponential part of a shard request. */
    public static final double SHARD_EXP_MICROS = 200;
    /** Share of shard requests that are slow. */
    public static final double SLOW_SHARE = 0.01;
    /** Extra latency of a slow shard request. */
    public static final long SLOW_MICROS = 5_000;
    /** Merging the answers of a scatter-gather. */
    public static final long MERGE_MICROS = 100;

    /** The three ways of indexing {@code userId}. */
    public enum Index {
        /** Local (document-partitioned) index. */
        LOCAL("local"),
        /** Global index written in the same distributed transaction. */
        GLOBAL_SYNC("global sync"),
        /** Global index updated asynchronously from an outbox. */
        GLOBAL_ASYNC("global async");

        private final String label;

        Index(String label) {
            this.label = label;
        }

        /** @return the label used in tables and golden files */
        public String label() {
            return label;
        }
    }

    /**
     * One configuration's numbers.
     *
     * @param index             the index kind
     * @param queries           queries run (follow-ups included)
     * @param queryMs           query latency p50/p95/p99 (covering for global)
     * @param fetchQueryMs      p50/p95/p99 when the global query must fetch rows (same as queryMs for local)
     * @param shardsPerQuery    shards asked per query (covering)
     * @param shardsPerFetchQuery shards asked per query that fetches rows
     * @param insertMs          insert latency p50/p95/p99
     * @param shardsPerInsert   shards written synchronously per insert
     * @param crossShardInserts share of inserts that wrote two shards before acknowledging
     * @param staleFollowUps    share of read-your-own-write queries that missed the new order
     * @param lagMeanMs         mean index lag (async)
     * @param lagMaxMs          max index lag (async)
     * @param hottestShardShare busiest shard's share of all shard requests
     * @param shardRequestsPerSec shard requests per second, cluster-wide
     */
    public record Result(Index index, long queries, double[] queryMs, double[] fetchQueryMs, double shardsPerQuery,
                         double shardsPerFetchQuery, double[] insertMs, double shardsPerInsert,
                         double crossShardInserts, double staleFollowUps, double lagMeanMs, double lagMaxMs,
                         double hottestShardShare, double shardRequestsPerSec) {

        /** @return golden-file data */
        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("index", index.label());
            m.put("queries", queries);
            m.put("queryMs", List.of(queryMs[0], queryMs[1], queryMs[2]));
            m.put("fetchQueryMs", List.of(fetchQueryMs[0], fetchQueryMs[1], fetchQueryMs[2]));
            m.put("shardsPerQuery", shardsPerQuery);
            m.put("shardsPerFetchQuery", shardsPerFetchQuery);
            m.put("insertMs", List.of(insertMs[0], insertMs[1], insertMs[2]));
            m.put("shardsPerInsert", shardsPerInsert);
            m.put("crossShardInserts", crossShardInserts);
            m.put("staleFollowUps", staleFollowUps);
            m.put("indexLagMeanMs", lagMeanMs);
            m.put("indexLagMaxMs", lagMaxMs);
            m.put("hottestShardShare", hottestShardShare);
            m.put("shardRequestsPerSec", shardRequestsPerSec);
            return m;
        }
    }

    private record Event(long at, long seq, int kind, long userId, long orderId) {
    }

    private static final int QUERY = 0;
    private static final int INSERT = 1;
    private static final int FOLLOW_UP = 2;

    private ShardSim() {
    }

    /** @return local, global sync and global async */
    public static List<Result> runAll() {
        List<Result> out = new ArrayList<>();
        for (Index i : Index.values()) {
            out.add(run(i, 7));
        }
        return out;
    }

    /**
     * Runs one configuration.
     *
     * @param index the index kind
     * @param seed  random seed (the same seed gives the same arrivals for every kind)
     * @return the numbers
     */
    public static Result run(Index index, long seed) {
        GlobalMode mode = index == Index.GLOBAL_SYNC ? GlobalMode.SYNC : GlobalMode.ASYNC;
        ShardedOrders orders = new ShardedOrders(ShardedOrders.Config.defaults(mode));
        ShardMap map = orders.map();
        SplittableRandom load = new SplittableRandom(seed);
        for (int i = 0; i < PREFILL; i++) {
            orders.insert(1 + load.nextInt(USERS), 100 + load.nextInt(100_000), 0);
        }
        orders.deliver(Long.MAX_VALUE / 4);
        long[] before = orders.requestsPerShard().clone();
        long crossBefore = orders.crossShardWrites();

        SplittableRandom arrivals = new SplittableRandom(seed * 31 + 1);
        SplittableRandom latency = new SplittableRandom(seed * 17 + 3);
        Zipf hot = new Zipf(USERS, 0.8);
        PriorityQueue<Event> events = new PriorityQueue<>(
                (a, b) -> a.at() != b.at() ? Long.compare(a.at(), b.at()) : Long.compare(a.seq(), b.seq()));
        long seq = 0;
        long end = SECONDS * 1_000_000L;
        long base = 1_000_000L; // start after the load, so lags are measured from here
        for (double t = Stats.exp(arrivals, 1e6 / QUERIES_PER_SEC); t < end; t += Stats.exp(arrivals, 1e6 / QUERIES_PER_SEC)) {
            events.add(new Event(base + (long) t, seq++, QUERY, hot.next(arrivals), 0));
        }
        for (double t = Stats.exp(arrivals, 1e6 / INSERTS_PER_SEC); t < end; t += Stats.exp(arrivals, 1e6 / INSERTS_PER_SEC)) {
            events.add(new Event(base + (long) t, seq++, INSERT, 1 + arrivals.nextInt(USERS), 0));
        }

        int expected = (QUERIES_PER_SEC + 2 * INSERTS_PER_SEC) * SECONDS * 2;
        LatencyHistogram query = Stats.histogram(expected);
        LatencyHistogram fetch = Stats.histogram(expected);
        LatencyHistogram insert = Stats.histogram(INSERTS_PER_SEC * SECONDS * 2);
        long queries = 0;
        long shardsAsked = 0;
        long shardsAskedFetch = 0;
        long inserts = 0;
        long shardsWritten = 0;
        long followUps = 0;
        long stale = 0;
        while (!events.isEmpty()) {
            Event e = events.poll();
            orders.deliver(e.at());
            if (e.kind() == INSERT) {
                ShardedOrders.WriteResult w = orders.insert(e.userId(), 100 + arrivals.nextInt(100_000), e.at());
                inserts++;
                shardsWritten += w.shards().size();
                long took;
                if (w.crossShard()) {
                    // two-phase commit: prepare on both, then commit on both
                    took = Math.max(shard(latency), shard(latency)) + Math.max(shard(latency), shard(latency));
                } else {
                    took = shard(latency);
                }
                insert.record(took);
                events.add(new Event(e.at() + took + FOLLOW_UP_MICROS, seq++, FOLLOW_UP, e.userId(), w.id()));
                continue;
            }
            queries++;
            ShardedOrders.QueryResult r = index == Index.LOCAL
                    ? orders.queryLocal(e.userId(), false)
                    : orders.queryGlobal(e.userId(), true);
            if (e.kind() == FOLLOW_UP) {
                followUps++;
                boolean seen = r.rows().stream().anyMatch(o -> o.id() == e.orderId());
                if (!seen) {
                    stale++;
                }
            }
            if (index == Index.LOCAL) {
                long slowest = 0;
                for (int s = 0; s < SHARDS; s++) {
                    slowest = Math.max(slowest, shard(latency));
                }
                query.record(slowest + MERGE_MICROS);
                fetch.record(slowest + MERGE_MICROS);
                shardsAsked += SHARDS;
                shardsAskedFetch += SHARDS;
            } else {
                long first = shard(latency);
                query.record(first);
                shardsAsked += 1;
                Set<Integer> homes = new HashSet<>();
                for (ShardedOrders.Order o : r.rows()) {
                    homes.add(map.shardOf(o.id()));
                }
                long slowest = 0;
                for (int i = 0; i < homes.size(); i++) {
                    slowest = Math.max(slowest, shard(latency));
                }
                fetch.record(first + slowest + (homes.isEmpty() ? 0 : MERGE_MICROS));
                shardsAskedFetch += 1 + homes.size();
            }
        }

        long[] after = orders.requestsPerShard();
        long total = 0;
        long max = 0;
        for (int s = 0; s < after.length; s++) {
            long d = after[s] - before[s];
            total += d;
            max = Math.max(max, d);
        }
        double lagMean = index == Index.GLOBAL_ASYNC ? orders.meanLagMicros() / 1000.0 : 0;
        double lagMax = index == Index.GLOBAL_ASYNC ? orders.maxLagMicros() / 1000.0 : 0;
        return new Result(index, queries,
                ms3(query), ms3(fetch),
                Stats.round((double) shardsAsked / queries, 2),
                Stats.round((double) shardsAskedFetch / queries, 2),
                ms3(insert),
                Stats.round((double) shardsWritten / inserts, 2),
                Stats.round((double) (orders.crossShardWrites() - crossBefore) / inserts, 3),
                Stats.round((double) stale / Math.max(1, followUps), 3),
                Stats.round(lagMean, 2), Stats.round(lagMax, 2),
                Stats.round((double) max / total, 3),
                Stats.round((double) total / SECONDS, 0));
    }

    private static double[] ms3(LatencyHistogram h) {
        return new double[] {Stats.ms(h, 0.50), Stats.ms(h, 0.95), Stats.ms(h, 0.99)};
    }

    private static long shard(SplittableRandom rng) {
        long t = SHARD_BASE_MICROS + (long) Stats.exp(rng, SHARD_EXP_MICROS);
        if (rng.nextDouble() < SLOW_SHARE) {
            t += SLOW_MICROS;
        }
        return t;
    }
}
