package com.tutorials.indexing.examples;

import com.tutorials.indexing.btree.BPlusTree;
import com.tutorials.indexing.planner.CostModel;
import com.tutorials.indexing.planner.Executor;
import com.tutorials.indexing.planner.Plan;
import com.tutorials.indexing.planner.Planner;
import com.tutorials.indexing.planner.Query;
import com.tutorials.indexing.planner.Statistics;
import com.tutorials.indexing.sim.DiskModel;
import com.tutorials.indexing.storage.BufferPool;
import com.tutorials.indexing.storage.PageStore;
import com.tutorials.indexing.table.IndexBuild;
import com.tutorials.indexing.table.IndexDef;
import com.tutorials.indexing.table.RowGenerator;
import com.tutorials.indexing.table.Schema;
import com.tutorials.indexing.table.StandardIndexes;
import com.tutorials.indexing.table.Table;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;

/**
 * Examples 2 and 3 on the {@code orders} table: composite, covering and partial indexes and the
 * cost-based planner (example 2); what indexes cost writers, bloat and rebuilds, and online vs
 * blocking index builds (example 3).
 *
 * @author Animesh Kumar Dubey
 */
final class IndexExamples {

    private static final long C0 = RowGenerator.EPOCH;
    /** First half of the 100,000-row table's time range. */
    private static final long HALF = 500_000;

    private IndexExamples() {
    }

    static Table orders(int rows, int users, int poolPages, long seed) {
        Table t = new Table("orders", new BufferPool(new PageStore(4096), poolPages));
        RowGenerator g = new RowGenerator(seed, users);
        for (int i = 0; i < rows; i++) {
            t.insert(g.next(t.nextId()));
        }
        return t;
    }

    private static Map<String, Object> runAll(Query q, Table t, Statistics s, CostModel cost) {
        Planner.Choice c = Planner.plan(q, t, s, cost);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("query", q.describe().get("where"));
        if (!q.select().isEmpty()) {
            m.put("select", q.select());
        }
        m.put("chosen", c.chosen().name());
        m.put("estimatedRows", Math.round(c.chosen().estimatedRows()));
        List<Object> plans = new ArrayList<>();
        String best = null;
        double bestCost = Double.MAX_VALUE;
        for (Plan p : c.considered()) {
            Executor.Result r = Executor.run(p, q, t, 0);
            double actual = Executor.actualCost(p, q, r.actual(), t, cost);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("plan", p.name());
            row.put("estimatedCost", StorageExamples.round(p.cost(), 1));
            row.put("actualCost", StorageExamples.round(actual, 1));
            row.put("estimatedPages", Math.round(p.estimatedPages()));
            row.put("pageAccesses", r.actual().pagesRead());
            row.put("coldRandomReads", r.actual().randomReads());
            row.put("coldSequentialReads", r.actual().sequentialReads());
            row.put("indexEntries", r.actual().indexEntries());
            row.put("rows", r.actual().rows());
            plans.add(row);
            if (actual < bestCost) {
                bestCost = actual;
                best = p.name();
            }
            if (p == c.chosen()) {
                m.put("actualRows", r.actual().rows());
            }
        }
        m.put("plans", plans);
        m.put("bestByActualCost", best);
        return m;
    }

    // ------------------------------------------------------------------ example 2

    static Object compositeAndCovering() {
        Table t = orders(100_000, 20_000, 2_000, 7);
        t.createIndex(IndexDef.on("orders_user_created", "userId", "createdAt").including("amount"));
        t.createIndex(IndexDef.on("orders_created_user", "createdAt", "userId"));
        t.createIndex(IndexDef.on("orders_status", "status"));
        t.createIndex(IndexDef.on("orders_status_created", "status", "createdAt"));
        t.createIndex(IndexDef.on("orders_pending", "createdAt").where("status", Schema.PENDING));
        t.createIndex(IndexDef.on("orders_amount", "amount"));
        Statistics s = Statistics.analyze(t, 3_000, 1);
        CostModel pg = CostModel.postgres();
        Map<String, Object> m = new LinkedHashMap<>();
        Map<String, Object> table = new LinkedHashMap<>();
        table.put("rows", t.rowCount());
        table.put("heapPages", t.heapPageCount());
        table.put("rowsPerPage", t.rowsPerPage());
        List<Object> sizes = new ArrayList<>();
        for (Table.Index idx : t.indexes()) {
            BPlusTree.Stats st = idx.tree().stats();
            Map<String, Object> row = new LinkedHashMap<>(idx.def().describe());
            row.put("entries", st.entries());
            row.put("leafPages", st.leafPages());
            row.put("height", st.height());
            sizes.add(row);
        }
        table.put("indexes", sizes);
        m.put("table", table);

        m.put("columnOrder", runAll(Query.where("userId", 42).between("createdAt", C0, C0 + HALF), t, s, pg));
        Map<String, Object> covering = new LinkedHashMap<>();
        covering.put("allColumns", runAll(Query.where("userId", 42), t, s, pg));
        covering.put("indexedColumnsOnly",
                runAll(Query.where("userId", 42).select("id", "createdAt", "amount"), t, s, pg));
        m.put("covering", covering);
        m.put("partial", runAll(Query.where("status", Schema.PENDING).between("createdAt", C0 + 200_000, C0 + 300_000),
                t, s, pg));

        List<Object> crossover = new ArrayList<>();
        for (double share : new double[] {0.001, 0.01, 0.05, 0.2, 0.5}) {
            long width = Math.round(99_900 * share);
            Map<String, Object> row = runAll(Query.all().between("amount", 10_000, 10_000 + width), t, s, pg);
            row.put("share", share);
            crossover.add(row);
        }
        m.put("selectivityCrossover", crossover);

        List<Object> statuses = new ArrayList<>();
        for (int st = 0; st < 4; st++) {
            statuses.add(runAll(Query.where("status", st), t, s, pg));
        }
        m.put("statusEquality", statuses);

        Map<String, Object> noStats = new LinkedHashMap<>();
        Statistics none = Statistics.none(t);
        Query narrow = Query.all().between("amount", 10_000, 10_100);
        noStats.put("paidAnalyzed", runAll(Query.where("status", 0), t, s, pg));
        noStats.put("paidNeverAnalyzed", runAll(Query.where("status", 0), t, none, pg));
        noStats.put("narrowRangeAnalyzed", runAll(narrow, t, s, pg));
        noStats.put("narrowRangeNeverAnalyzed", runAll(narrow, t, none, pg));
        m.put("withoutStatistics", noStats);

        Map<String, Object> ssd = new LinkedHashMap<>();
        Query cancelled = Query.where("status", 3);
        ssd.put("randomPageCost4", runAll(cancelled, t, s, pg));
        ssd.put("randomPageCost1_1", runAll(cancelled, t, s, pg.withRandomPage(1.1)));
        m.put("randomPageCost", ssd);
        return m;
    }

    // ------------------------------------------------------------------ example 3

    static Object writeCostAndBuilds() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("pagesPerInsert", pagesPerInsert());
        m.put("bloatAndRebuild", bloat());
        m.put("onlineVsBlockingBuild", builds());
        m.put("buildWithoutCatchUp", noCatchUp());
        m.put("crashDuringBackfill", crash());
        return m;
    }

    private static Object pagesPerInsert() {
        List<Object> out = new ArrayList<>();
        for (int n : new int[] {0, 1, 3, 8}) {
            Table t = orders(20_000, 2_000, 1 << 20, 11);
            for (IndexDef d : StandardIndexes.first(n)) {
                t.createIndex(d);
            }
            BufferPool p = t.pool();
            p.checkpoint();
            p.resize(500);
            p.clear();
            RowGenerator g = new RowGenerator(12, 2_000);
            long entries = t.indexEntryWrites();
            long writes = p.store().writes();
            BufferPool.Snapshot before = p.snapshot();
            for (int i = 1; i <= 2_000; i++) {
                t.insert(g.next(t.nextId()));
                if (i % 200 == 0) {
                    p.checkpoint();
                }
            }
            BufferPool.Snapshot d = p.snapshot().minus(before);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("secondaryIndexes", n);
            row.put("indexEntriesPerInsert", StorageExamples.round((t.indexEntryWrites() - entries) / 2_000.0, 2));
            row.put("pageAccessesPerInsert", StorageExamples.round(d.logical() / 2_000.0, 2));
            row.put("diskReadsPerInsert", StorageExamples.round(d.misses() / 2_000.0, 2));
            row.put("pageWritesPerInsert", StorageExamples.round((p.store().writes() - writes) / 2_000.0, 2));
            out.add(row);
        }
        return out;
    }

    private static Object bloat() {
        List<Object> out = new ArrayList<>();
        for (double threshold : new double[] {0.0, 0.4}) {
            Table t = new Table("orders", new BufferPool(new PageStore(4096), 1 << 20), 0.9, threshold);
            RowGenerator g = new RowGenerator(13, 5_000);
            for (int i = 0; i < 50_000; i++) {
                t.insert(g.next(t.nextId()));
            }
            t.createIndex(IndexDef.on("orders_amount", "amount"));
            BPlusTree.Stats full = t.index("orders_amount").tree().stats();
            SplittableRandom r = new SplittableRandom(14);
            for (long id = 1; id <= 50_000; id++) {
                if (r.nextInt(10) != 0) {
                    t.delete(id);
                }
            }
            Query q = Query.all().between("amount", 40_000, 50_000).select("id", "amount");
            Statistics s = Statistics.analyze(t, 3_000, 1);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("mergeThreshold", threshold);
            row.put("leafPagesBefore", full.leafPages());
            row.put("rowsLeft", t.rowCount());
            BPlusTree.Stats after = t.index("orders_amount").tree().stats();
            row.put("leafPagesAfterDeletes", after.leafPages());
            row.put("leafFillAfterDeletes", StorageExamples.round(after.leafFill(), 3));
            Plan plan = Planner.plan(q, t, s, CostModel.postgres()).chosen();
            row.put("plan", plan.name());
            row.put("rangeScanPagesAfterDeletes", Executor.run(plan, q, t, 0).actual().pagesRead());
            Table.BuildReport rb = t.rebuild("orders_amount");
            BPlusTree.Stats rebuilt = t.index("orders_amount").tree().stats();
            row.put("leafPagesAfterRebuild", rebuilt.leafPages());
            row.put("leafFillAfterRebuild", StorageExamples.round(rebuilt.leafFill(), 3));
            row.put("rebuildPagesWritten", rb.pagesWritten());
            row.put("rangeScanPagesAfterRebuild", Executor.run(plan, q, t, 0).actual().pagesRead());
            row.put("verify", String.valueOf(t.verifyIndex("orders_amount")));
            out.add(row);
        }
        return out;
    }

    /**
     * Modelled time of index-build work: page accesses, disk reads, entries, and pages written (the
     * new index of a blocking build, the dirty pages an online step pushed out of the pool). A page
     * read or written costs the sequential price for both builds, so the two can be compared.
     */
    private static long buildMicros(BufferPool.Snapshot d, long entries, long pagesWritten) {
        return d.logical() * DiskModel.CPU_PER_PAGE_MICROS + d.misses() * DiskModel.SEQ_PAGE_MICROS + entries
                + pagesWritten * DiskModel.SEQ_PAGE_MICROS;
    }

    private static final long INSERT_EVERY_MICROS = 100; // 10,000 inserts per second
    private static final long PAUSE_MICROS = 1_000;

    private static Object builds() {
        Map<String, Object> m = new LinkedHashMap<>();
        IndexDef def = IndexDef.on("orders_seller_status", "sellerId", "status");

        Table blocking = orders(50_000, 5_000, 500, 15);
        BufferPool.Snapshot before = blocking.pool().snapshot();
        Table.BuildReport r = blocking.createIndex(def);
        long took = buildMicros(blocking.pool().snapshot().minus(before), r.entries(), r.pagesWritten());
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("buildMs", took / 1000.0);
        b.put("insertsArrivingDuringBuild", took / INSERT_EVERY_MICROS);
        b.put("longestInsertWaitMs", took / 1000.0);
        b.put("entries", r.entries());
        b.put("leafFill", StorageExamples.round(r.leafFill(), 3));
        b.put("verify", String.valueOf(blocking.verifyIndex(def.name())));
        m.put("blocking", b);
        m.put("online", online(def, true));
        return m;
    }

    /**
     * An online build with 10,000 inserts per second arriving: every batch holds the table for
     * its own (modelled) time, inserts that arrive meanwhile wait for it, and the builder pauses
     * 1 ms between batches.
     */
    private static Map<String, Object> online(IndexDef def, boolean catchUp) {
        Table t = orders(50_000, 5_000, 500, 15);
        RowGenerator g = new RowGenerator(16, 5_000);
        IndexBuild build = t.startOnlineBuild(def, 500, catchUp);
        long now = 0;
        long nextInsert = INSERT_EVERY_MICROS;
        long longestWait = 0;
        long inserts = 0;
        long deletes = 0;
        long longestStep = 0;
        SplittableRandom r = new SplittableRandom(17);
        while (build.phase() != IndexBuild.Phase.READY) {
            BufferPool.Snapshot before = t.pool().snapshot();
            long entriesBefore = build.backfilled() + build.applied();
            build.step();
            BufferPool.Snapshot did = t.pool().snapshot().minus(before);
            long work = buildMicros(did, build.backfilled() + build.applied() - entriesBefore, did.diskWrites());
            longestStep = Math.max(longestStep, work);
            now += work;
            // inserts that arrived during the step waited for it
            while (nextInsert <= now) {
                longestWait = Math.max(longestWait, now - nextInsert);
                deletes += write(t, g, r);
                inserts++;
                nextInsert += INSERT_EVERY_MICROS;
            }
            if (build.phase() == IndexBuild.Phase.READY) {
                break;
            }
            // then the builder pauses and inserts go straight through
            long pauseEnd = now + PAUSE_MICROS;
            while (nextInsert <= pauseEnd) {
                deletes += write(t, g, r);
                inserts++;
                nextInsert += INSERT_EVERY_MICROS;
            }
            now = pauseEnd;
        }
        Map<String, Object> o = new LinkedHashMap<>();
        o.put("buildMs", now / 1000.0);
        o.put("batches", build.batches());
        o.put("insertsDuringBuild", inserts);
        o.put("deletesDuringBuild", deletes);
        o.put("longestInsertWaitMs", longestWait / 1000.0);
        o.put("longestBatchMs", longestStep / 1000.0);
        o.put("changesLogged", build.logged());
        o.put("catchUpSteps", build.catchUpSteps());
        o.put("changesAppliedByFinalStep", build.finalCatchUp());
        o.put("entries", t.index(def.name()).tree().stats().entries());
        o.put("rows", t.rowCount());
        o.put("verify", String.valueOf(t.verifyIndex(def.name())));
        return o;
    }

    /** One concurrent insert, and now and then a delete of an old order. */
    private static int write(Table t, RowGenerator g, SplittableRandom r) {
        t.insert(g.next(t.nextId()));
        if (r.nextInt(10) == 0) {
            long victim = 1 + r.nextInt((int) (t.nextId() - 1));
            return t.delete(victim) != null ? 1 : 0;
        }
        return 0;
    }

    private static Object noCatchUp() {
        return online(IndexDef.on("orders_seller_status", "sellerId", "status"), false);
    }

    private static Object crash() {
        Table t = orders(20_000, 2_000, 1 << 20, 18);
        IndexDef def = IndexDef.on("orders_product", "productId");
        IndexBuild build = t.startOnlineBuild(def, 1_000, true);
        build.step();
        build.step();
        build.crashMidBatch(600); // 600 rows of the third batch written, cursor not saved
        long afterCrash = t.index(def.name()).tree().stats().entries();
        int steps = build.runToCompletion();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("batchRows", 1_000);
        m.put("entriesWhenCrashed", afterCrash);
        m.put("rowsRedoneAfterRestart", 600);
        m.put("stepsToFinish", steps);
        m.put("entries", t.index(def.name()).tree().stats().entries());
        m.put("rows", t.rowCount());
        m.put("verify", String.valueOf(t.verifyIndex(def.name())));
        return m;
    }
}
