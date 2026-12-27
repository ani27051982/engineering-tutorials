package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.indexing.IndexingService;
import com.tutorials.indexing.metrics.Metrics;
import com.tutorials.indexing.planner.Query;
import com.tutorials.indexing.support.VirtualClock;
import com.tutorials.indexing.table.IndexDef;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The service without HTTP: query parsing, plans, online builds stepped by hand between inserts,
 * automatic ANALYZE, the sharded copy on a virtual clock, metrics and event logs.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ServiceTest {

    private final VirtualClock clock = new VirtualClock();
    private final Metrics metrics = new Metrics();
    private final List<String> log = new ArrayList<>();
    private final IndexingService service = new IndexingService(IndexingService.Config.forTests(), clock, metrics,
            log::add);

    @Test
    void queryStringsBecomeQueries() {
        Query q = IndexingService.parse(Map.of("userId", "42", "createdAt", "10..20", "select", "id,amount"));
        assertEquals(Map.of("userId", 42L), q.eq());
        assertEquals("createdAt", q.rangeColumn());
        assertEquals(10, q.rangeFrom());
        assertEquals(20, q.rangeTo());
        assertEquals(List.of("id", "amount"), q.select());
        assertEquals(Map.of("status", 2L), IndexingService.parse(Map.of("status", "pending")).eq());
        assertThrows(IllegalArgumentException.class, () -> IndexingService.parse(Map.of("nope", "1")));
        assertThrows(IllegalArgumentException.class,
                () -> IndexingService.parse(Map.of("amount", "1..2", "createdAt", "1..2")));
    }

    @Test
    @SuppressWarnings("unchecked")
    void aQueryReportsItsPlanAndWhatItRead() {
        Map<String, Object> r = service.query(Query.where("userId", 42).select("id", "amount"), 5, null);
        Map<String, Object> plan = (Map<String, Object>) r.get("plan");
        assertEquals("IndexOnlyScan", plan.get("plan"));
        Map<String, Object> actual = (Map<String, Object>) r.get("actual");
        assertEquals(0L, ((Number) actual.get("heapFetches")).longValue());
        assertTrue(metrics.scrape().contains("indexing_query_plans_total{plan=\"IndexOnlyScan\"} 1\n"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void anOnlineBuildIsInvisibleToThePlannerUntilReadyAndThenCorrect() {
        Map<String, Object> created = service.createIndex(IndexDef.on("orders_seller", "sellerId"), true);
        assertEquals("building", created.get("state"));
        Query q = Query.where("sellerId", 7);
        for (int i = 0; i < 50; i++) {
            service.insert(Map.of("sellerId", 7));
        }
        assertEquals("SeqScan", ((Map<String, Object>) service.explain(q, null).get("plan")).get("plan"));
        while (service.stepBuilds() > 0) {
            service.insert(Map.of("sellerId", 7));
        }
        assertEquals("ready", service.index("orders_seller").get("state"));
        assertNull(service.verify("orders_seller"));
        assertEquals("IndexScan", ((Map<String, Object>) service.explain(q, null).get("plan")).get("plan"));
        assertTrue(log.stream().anyMatch(l -> l.contains("\"msg\":\"index_build_started\"")));
    }

    @Test
    @SuppressWarnings("unchecked")
    void manyChangesTriggerAnAutomaticAnalyze() {
        Map<String, Object> before = (Map<String, Object>) service.stats().get("statistics");
        assertEquals(5_000L, ((Number) before.get("rowsAtAnalyze")).longValue());
        for (int i = 0; i < 600; i++) {
            service.insert(Map.of());
        }
        Map<String, Object> after = (Map<String, Object>) service.stats().get("statistics");
        // The trigger is changes > max(500, rows / 10) on the current row count: 556 > 555.
        assertEquals(5_556L, ((Number) after.get("rowsAtAnalyze")).longValue());
        assertTrue(log.stream().anyMatch(l -> l.contains("\"msg\":\"analyze\"") && l.contains("\"reason\":\"auto\"")));
    }

    @Test
    void theAsyncGlobalIndexCatchesUpAsTheClockMoves() {
        Map<String, Object> w = service.shardedInsert(424_242, 1_000);
        assertEquals(1, w.get("shardsWrittenGlobalAsync"));
        assertEquals(1, ((Number) service.shardedQuery(424_242, "local", false).get("count")).intValue());
        assertEquals(1, ((Number) service.shardedQuery(424_242, "global-sync", true).get("count")).intValue());
        assertEquals(0, ((Number) service.shardedQuery(424_242, "global", true).get("count")).intValue());
        assertTrue(metrics.scrape().contains("indexing_global_index_pending_updates 1\n"));
        clock.advance(20_000);
        assertEquals(1, ((Number) service.shardedQuery(424_242, "global", true).get("count")).intValue());
        assertTrue(metrics.scrape().contains("indexing_sharded_shards_touched_total{index=\"local\"} 16\n"));
    }

    @Test
    void aBlockingBuildIsReadyAtOnceAndADuplicateNameIsRefused() {
        Map<String, Object> idx = service.createIndex(IndexDef.on("orders_country", "country"), false);
        assertEquals("ready", idx.get("state"));
        assertThrows(IllegalArgumentException.class,
                () -> service.createIndex(IndexDef.on("orders_country", "amount"), false));
        service.dropIndex("orders_country");
        assertThrows(java.util.NoSuchElementException.class, () -> service.index("orders_country"));
    }

    @Test
    void aNumberWithAFractionIsRefusedAndNotCutOff() {
        long rows = rowsNow();
        for (Object bad : List.of(19.99, 1e300, "19.99", true)) {
            assertThrows(IllegalArgumentException.class, () -> service.insert(Map.of("amount", bad)), "amount " + bad);
            assertThrows(IllegalArgumentException.class, () -> service.insert(Map.of("userId", bad)), "userId " + bad);
        }
        assertThrows(IllegalArgumentException.class, () -> service.insert(Map.of("amount", -5L)));
        assertThrows(IllegalArgumentException.class, () -> service.insert(Map.of("userId", 0L)));
        assertEquals(rows, rowsNow(), "nothing was stored");
        assertEquals(1_999L, service.insert(Map.of("amount", 1_999L)).get("amount"));
    }

    @SuppressWarnings("unchecked")
    private long rowsNow() {
        return ((Number) ((Map<String, Object>) service.stats().get("table")).get("rows")).longValue();
    }

    @Test
    void aRandomPageCostThatIsNoNumberIsRefused() {
        for (double bad : new double[] {Double.NaN, 0.05, 101, Double.POSITIVE_INFINITY}) {
            assertThrows(IllegalArgumentException.class, () -> service.explain(Query.where("userId", 42), bad), "" + bad);
        }
    }

    @Test
    void deletesCountTheIndexEntriesTheyRemove() {
        long id = ((Number) service.insert(Map.of("status", "pending")).get("id")).longValue();
        assertTrue(metrics.scrape().contains("indexing_index_entry_writes_total 3\n"));
        service.delete(id);
        assertTrue(metrics.scrape().contains("indexing_index_entry_writes_total 6\n"),
                "primary key, user index and pending index lose one entry each");
    }

    @Test
    void theLagOfTheAsyncIndexIsMeasuredUntilTheUpdateIsApplied() {
        assertTrue(metrics.scrape().contains("indexing_global_index_lag_max_seconds 0\n"), "loading does not count");
        service.shardedInsert(424_242, 1_000);
        clock.advance(10_000_000); // nobody ran the applier for 10 s
        assertEquals(1, ((Number) service.shardedQuery(424_242, "global", true).get("count")).intValue());
        assertTrue(metrics.scrape().contains("indexing_global_index_lag_max_seconds 10\n"), metrics.scrape());
    }

    @Test
    void stoppingTheServiceEndsARunningOnlineBuild() throws Exception {
        // 5,000 batches of one row with a pause of 1 ms each: the build needs seconds, stop comes at once.
        IndexingService s = new IndexingService(new IndexingService.Config(5_000, 500, 200, 1, 1, 100, true, 42),
                clock, new Metrics(), line -> { });
        s.start();
        s.createIndex(IndexDef.on("orders_stop_me", "amount"), true);
        s.stop();
        for (Thread t : Thread.getAllStackTraces().keySet()) {
            if (t.getName().equals("index-build-orders_stop_me")) {
                t.join();
            }
        }
        assertEquals("building", s.index("orders_stop_me").get("state"), "the build thread ended before the build did");
    }
}
