package com.tutorials.indexing.sim;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The deterministic load simulation: storage engines (B+ tree vs LSM), the write cost of
 * secondary indexes (0, 3, 8) and local vs global indexes on 16 shards. Every number comes from a
 * virtual clock and seeded random numbers, so it is the same on every machine and is checked
 * against {@code tests/regression/golden/load_test.json}.
 *
 * @author Animesh Kumar Dubey
 */
public final class Simulation {

    /**
     * All three parts.
     *
     * @param storage storage engine runs
     * @param writes  index write-cost runs
     * @param shards  sharded index runs
     */
    public record Results(List<StorageSim.Result> storage, List<IndexWriteSim.Result> writes,
                          List<ShardSim.Result> shards) {

        /** @return golden-file data */
        public Map<String, Object> toGolden() {
            Map<String, Object> m = new LinkedHashMap<>();
            Map<String, Object> s = new LinkedHashMap<>();
            s.put("modelledRows", StorageSim.MODELLED_ROWS);
            s.put("sampledRows", StorageSim.SAMPLED_ROWS);
            s.put("opsPerSec", StorageSim.RATE);
            s.put("seconds", StorageSim.SECONDS);
            List<Object> runs = new ArrayList<>();
            storage.forEach(r -> runs.add(r.toMap()));
            s.put("runs", runs);
            m.put("storageEngines", s);
            Map<String, Object> w = new LinkedHashMap<>();
            w.put("sampledRows", IndexWriteSim.SAMPLED_ROWS);
            w.put("inserts", IndexWriteSim.INSERTS);
            w.put("writers", IndexWriteSim.WRITERS);
            List<Object> wr = new ArrayList<>();
            writes.forEach(r -> wr.add(r.toMap()));
            w.put("runs", wr);
            m.put("secondaryIndexWriteCost", w);
            Map<String, Object> sh = new LinkedHashMap<>();
            sh.put("shards", ShardSim.SHARDS);
            sh.put("orders", ShardSim.PREFILL);
            sh.put("users", ShardSim.USERS);
            sh.put("queriesPerSec", ShardSim.QUERIES_PER_SEC);
            sh.put("insertsPerSec", ShardSim.INSERTS_PER_SEC);
            sh.put("seconds", ShardSim.SECONDS);
            List<Object> sr = new ArrayList<>();
            shards.forEach(r -> sr.add(r.toMap()));
            sh.put("runs", sr);
            m.put("shardedSecondaryIndexes", sh);
            return m;
        }
    }

    private static Results cached;

    private Simulation() {
    }

    /**
     * Runs everything once per JVM (tests share the result).
     *
     * @return the results
     */
    public static synchronized Results runAll() {
        if (cached == null) {
            cached = new Results(StorageSim.runAll(), IndexWriteSim.runAll(), ShardSim.runAll());
        }
        return cached;
    }

    /**
     * Prints the three tables.
     *
     * @param r the results
     */
    public static void print(Results r) {
        System.out.println("(a) Deterministic simulation (virtual clock; same numbers on every machine)");
        System.out.printf(Locale.ROOT, "%n  1. Storage engines: %,d-row table modelled (%,d rows sampled), %,d ops/s for "
                + "%d s, 4 disk channels, pool = 10%% of the B+ tree%n", StorageSim.MODELLED_ROWS,
                StorageSim.SAMPLED_ROWS, StorageSim.RATE, StorageSim.SECONDS);
        System.out.printf(Locale.ROOT, "  %-12s %-12s %-20s %-20s %6s %7s %6s %6s %6s%n", "workload", "engine",
                "point p50/p95/p99", "range p50/p95/p99", "ins p99", "pg/read", "pg/rng", "WA", "SA");
        for (StorageSim.Result s : r.storage()) {
            Map<String, Object> m = s.toMap();
            System.out.printf(Locale.ROOT, "  %-12s %-12s %-20s %-20s %6.3f %7.2f %6.2f %6.2f %6.2f%n",
                    m.get("workload"), m.get("engine"), triple(m.get("pointMs")), triple(m.get("rangeMs")),
                    third(m.get("insertMs")), m.get("pagesPerPointRead"), m.get("pagesPerRangeScan"),
                    m.get("writeAmplification"), m.get("spaceAmplification"));
        }
        System.out.printf(Locale.ROOT, "%n  2. Secondary indexes and insert throughput: %,d rows sampled, %d writers, "
                + "%,d inserts%n", IndexWriteSim.SAMPLED_ROWS, IndexWriteSim.WRITERS, IndexWriteSim.INSERTS);
        System.out.printf(Locale.ROOT, "  %-8s %12s %-20s %9s %10s %11s%n", "indexes", "inserts/s",
                "insert p50/p95/p99", "pages/ins", "disk rd/ins", "page wr/ins");
        for (IndexWriteSim.Result w : r.writes()) {
            System.out.printf(Locale.ROOT, "  %-8d %,12.0f %-20s %9.2f %10.2f %11.2f%n", w.indexes(),
                    w.insertsPerSec(), triple(List.of(w.latencyMs()[0], w.latencyMs()[1], w.latencyMs()[2])),
                    w.pagesPerInsert(), w.diskReadsPerInsert(), w.pageWritesPerInsert());
        }
        System.out.printf(Locale.ROOT, "%n  3. Local vs global index on userId, %d shards: %,d orders, %,d queries/s + "
                + "a read 5 ms after each of %,d inserts/s, %d s%n", ShardSim.SHARDS, ShardSim.PREFILL,
                ShardSim.QUERIES_PER_SEC, ShardSim.INSERTS_PER_SEC, ShardSim.SECONDS);
        System.out.printf(Locale.ROOT, "  %-13s %-20s %7s %7s %-20s %8s %7s %7s %8s%n", "index", "query p50/p95/p99",
                "shards", "+fetch", "insert p50/p95/p99", "x-shard", "stale", "lag ms", "hottest");
        for (ShardSim.Result s : r.shards()) {
            System.out.printf(Locale.ROOT, "  %-13s %-20s %7.2f %7.2f %-20s %7.1f%% %6.1f%% %7.1f %7.1f%%%n",
                    s.index().label(), triple(List.of(s.queryMs()[0], s.queryMs()[1], s.queryMs()[2])),
                    s.shardsPerQuery(), s.shardsPerFetchQuery(),
                    triple(List.of(s.insertMs()[0], s.insertMs()[1], s.insertMs()[2])), s.crossShardInserts() * 100,
                    s.staleFollowUps() * 100, s.lagMaxMs(), s.hottestShardShare() * 100);
        }
        System.out.println();
        System.out.println("    latencies in ms; pg = page accesses; WA/SA = write/space amplification; shards = shards");
        System.out.println("    asked per covering query, +fetch = when rows are fetched too; stale = reads 5 ms after");
        System.out.println("    an insert that missed it; hottest = busiest shard's share of shard requests.");
    }

    private static String triple(Object list) {
        List<?> l = (List<?>) list;
        return String.format(Locale.ROOT, "%.3f/%.3f/%.3f", l.get(0), l.get(1), l.get(2));
    }

    private static double third(Object list) {
        return ((Number) ((List<?>) list).get(2)).doubleValue();
    }
}
