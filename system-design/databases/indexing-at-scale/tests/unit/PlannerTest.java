package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.indexing.planner.ColumnStats;
import com.tutorials.indexing.planner.CostModel;
import com.tutorials.indexing.planner.Executor;
import com.tutorials.indexing.planner.Plan;
import com.tutorials.indexing.planner.Planner;
import com.tutorials.indexing.planner.Query;
import com.tutorials.indexing.planner.Statistics;
import com.tutorials.indexing.storage.BufferPool;
import com.tutorials.indexing.storage.PageStore;
import com.tutorials.indexing.table.IndexDef;
import com.tutorials.indexing.table.RowGenerator;
import com.tutorials.indexing.table.Schema;
import com.tutorials.indexing.table.Table;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The cost-based planner's decisions on a 50,000-row table, each checked against what the plans
 * really cost when run: every plan returns the same rows, and the planner picks the cheapest one
 * when its estimates are right.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class PlannerTest {

    private static final long C0 = RowGenerator.EPOCH;
    private static Table t;
    private static Statistics stats;

    @BeforeAll
    static void load() {
        t = new Table("orders", new BufferPool(new PageStore(4096), 1_000));
        RowGenerator g = new RowGenerator(3, 10_000);
        for (int i = 0; i < 50_000; i++) {
            t.insert(g.next(t.nextId()));
        }
        t.createIndex(IndexDef.on("orders_user_created", "userId", "createdAt").including("amount"));
        t.createIndex(IndexDef.on("orders_created_user", "createdAt", "userId"));
        t.createIndex(IndexDef.on("orders_status", "status"));
        t.createIndex(IndexDef.on("orders_pending", "createdAt").where("status", Schema.PENDING));
        t.createIndex(IndexDef.on("orders_amount", "amount"));
        stats = Statistics.analyze(t, 3_000, 1);
    }

    private static Planner.Choice plan(Query q) {
        return Planner.plan(q, t, stats, CostModel.postgres());
    }

    private static String chosen(Query q) {
        return plan(q).chosen().name();
    }

    @Test
    void everyPlanReturnsTheSameRows() {
        List<Query> queries = List.of(
                Query.where("userId", 77),
                Query.where("userId", 77).select("id", "amount"),
                Query.where("userId", 77).between("createdAt", C0, C0 + 250_000),
                Query.where("status", Schema.PENDING).between("createdAt", C0 + 100_000, C0 + 200_000),
                Query.all().between("amount", 5_000, 6_000),
                Query.where("status", 3).and("country", 7));
        for (Query q : queries) {
            List<Plan> plans = plan(q).considered();
            assertTrue(plans.size() >= 2, q.describe().toString());
            List<Map<String, Object>> first = sorted(Executor.run(plans.get(0), q, t, 100_000).rows());
            for (Plan p : plans) {
                assertEquals(first, sorted(Executor.run(p, q, t, 100_000).rows()), p.name() + " for " + q.describe());
            }
        }
    }

    private static List<Map<String, Object>> sorted(List<Map<String, Object>> rows) {
        return rows.stream().sorted((a, b) -> Long.compare(((Number) a.get("id")).longValue(),
                ((Number) b.get("id")).longValue())).collect(Collectors.toList());
    }

    @Test
    void aSelectiveEqualityUsesTheIndexAndACoveringOneSkipsTheHeap() {
        assertEquals("IndexScan(orders_user_created)", chosen(Query.where("userId", 77)));
        assertEquals("IndexOnlyScan(orders_user_created)",
                chosen(Query.where("userId", 77).select("id", "createdAt", "amount")));
        Executor.Result only = Executor.run(plan(Query.where("userId", 77).select("id", "amount")).chosen(),
                Query.where("userId", 77).select("id", "amount"), t, 100);
        assertEquals(0, only.actual().heapFetches());
    }

    @Test
    void equalityColumnsFirstRangeColumnLastReadsFarFewerEntries() {
        Query q = Query.where("userId", 77).between("createdAt", C0, C0 + 250_000);
        assertEquals("IndexScan(orders_user_created)", chosen(q));
        Plan good = plan(q).considered().stream().filter(p -> "orders_user_created".equals(p.index()))
                .findFirst().orElseThrow();
        Plan bad = plan(q).considered().stream().filter(p -> "orders_created_user".equals(p.index()))
                .findFirst().orElseThrow();
        long goodEntries = Executor.run(good, q, t, 0).actual().indexEntries();
        long badEntries = Executor.run(bad, q, t, 0).actual().indexEntries();
        assertTrue(goodEntries < 10, "seek on userId, then the createdAt range: " + goodEntries);
        assertTrue(badEntries > 20_000, "the createdAt range first: every user's orders in it: " + badEntries);
    }

    @Test
    void aPartialIndexIsUsedOnlyWhenTheQueryImpliesItsPredicate() {
        assertEquals("IndexScan(orders_pending)",
                chosen(Query.where("status", Schema.PENDING).between("createdAt", C0 + 100_000, C0 + 200_000)));
        assertFalse(plan(Query.where("status", 1).between("createdAt", C0 + 100_000, C0 + 200_000)).considered()
                .stream().anyMatch(p -> "orders_pending".equals(p.index())));
    }

    @Test
    void lowSelectivityAndWideRangesPreferAFullScan() {
        assertEquals("SeqScan", chosen(Query.where("status", 0)));
        assertEquals("SeqScan", chosen(Query.all().between("amount", 10_000, 60_000)));
        assertEquals("IndexScan(orders_amount)", chosen(Query.all().between("amount", 10_000, 10_100)));
    }

    @Test
    void thePlannersPickIsTheCheapestWhenRunForClearCases() {
        List<Query> clear = List.of(
                Query.where("userId", 77),
                Query.where("userId", 77).select("id", "amount"),
                Query.where("status", 0),
                Query.all().between("amount", 10_000, 10_100),
                Query.all().between("amount", 10_000, 60_000));
        for (Query q : clear) {
            Planner.Choice c = plan(q);
            Plan best = null;
            double bestCost = Double.MAX_VALUE;
            for (Plan p : c.considered()) {
                double a = Executor.actualCost(p, q, Executor.run(p, q, t, 0).actual(), t, CostModel.postgres());
                if (a < bestCost) {
                    bestCost = a;
                    best = p;
                }
            }
            assertEquals(best.name(), c.chosen().name(), q.describe().toString());
        }
    }

    @Test
    void aCheaperRandomPageCostTipsAMediumSelectivityQueryToTheIndex() {
        Query cancelled = Query.where("status", 3);
        assertEquals("SeqScan", chosen(cancelled));
        assertEquals("IndexScan(orders_status)",
                Planner.plan(cancelled, t, stats, CostModel.postgres().withRandomPage(1.1)).chosen().name());
    }

    @Test
    void rowEstimatesAreCloseForAnalyzedColumns() {
        for (Query q : List.of(Query.where("status", 0), Query.where("status", 3),
                Query.all().between("amount", 20_000, 30_000), Query.where("userId", 77).select("id"))) {
            Plan p = plan(q).chosen();
            long actual = Executor.run(p, q, t, 0).actual().rows();
            double est = p.estimatedRows();
            assertTrue(est > actual / 2.0 - 5 && est < actual * 2.0 + 5, q.describe() + ": " + est + " vs " + actual);
        }
    }

    @Test
    void analyzeFindsMostCommonValuesCorrelationAndDistinctCounts() {
        ColumnStats status = stats.column("status");
        assertEquals(4, status.mcvValues().size());
        assertEquals(0.70, status.mcvFreqs().get(status.mcvValues().indexOf(0L)), 0.03);
        assertEquals(1.0, stats.correlation("createdAt"), 0.01);
        assertEquals(0.0, stats.correlation("amount"), 0.05);
        assertEquals(10_000, stats.column("userId").distinct(), 2_500);
        assertEquals(0.70, stats.eq("status", 0), 0.03);
        assertEquals(0.10, stats.range("amount", 10_000, 20_000), 0.02);
        Statistics none = Statistics.none(t);
        assertFalse(none.analyzed());
        assertEquals(Statistics.DEFAULT_EQ, none.eq("status", 0), 1e-12);
    }

    @Test
    void explainOutputNamesThePlanAndTheRejectedOnes() {
        Map<String, Object> d = plan(Query.where("userId", 77)).describe();
        assertEquals("IndexScan", d.get("plan"));
        assertEquals("orders_user_created", d.get("index"));
        assertTrue(((List<?>) d.get("rejected")).size() >= 1);
    }

    @Test
    void aRangeWithNoUpperBoundIsEstimatedAsTheWholeTable() {
        Query open = Query.all().between("amount", 0, Long.MAX_VALUE);
        Plan p = plan(open).chosen();
        assertEquals("SeqScan", p.name(), "every row matches");
        assertEquals(50_000, p.estimatedRows(), 1);
        assertEquals(0.5, stats.range("amount", 50_050, Long.MAX_VALUE), 0.03);
    }

    @Test
    void aColumnWithExtremeValuesKeepsItsEstimatesBetweenZeroAndOne() {
        Table far = new Table("orders", new BufferPool(new PageStore(4096), 100));
        RowGenerator g = new RowGenerator(4, 10);
        for (int i = 0; i < 100; i++) {
            long[] c = g.next(far.nextId());
            c[Schema.index("createdAt")] = i % 2 == 0 ? Long.MIN_VALUE + i : Long.MAX_VALUE - i;
            far.insert(c);
        }
        Statistics s = Statistics.analyze(far, 100, 1);
        assertEquals(0.5, s.range("createdAt", Long.MIN_VALUE, 0), 0.05, "half of the rows are below zero");
        assertEquals(0.5, s.range("createdAt", 0, Long.MAX_VALUE), 0.05, "and half above");
    }

    @Test
    void thePartialColumnIsNotCountedTwiceWhenItIsAlsoAKeyColumn() {
        Table own = new Table("orders", new BufferPool(new PageStore(4096), 1_000));
        RowGenerator g = new RowGenerator(5, 1_000);
        for (int i = 0; i < 20_000; i++) {
            own.insert(g.next(own.nextId()));
        }
        own.createIndex(IndexDef.on("pending_by_time", "status", "createdAt").where("status", Schema.PENDING));
        Query q = Query.where("status", Schema.PENDING);
        Plan p = Planner.plan(q, own, Statistics.analyze(own, 20_000, 1), CostModel.postgres()).considered().stream()
                .filter(x -> "pending_by_time".equals(x.index())).findFirst().orElseThrow();
        long read = Executor.run(p, q, own, 0).actual().indexEntries();
        assertEquals(read, p.estimatedEntries(), read * 0.05, "the whole index is read: about 8% of the rows");
    }
}
