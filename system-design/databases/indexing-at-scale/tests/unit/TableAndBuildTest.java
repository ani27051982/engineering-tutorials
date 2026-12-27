package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.indexing.storage.BufferPool;
import com.tutorials.indexing.storage.PageStore;
import com.tutorials.indexing.table.IndexBuild;
import com.tutorials.indexing.table.IndexDef;
import com.tutorials.indexing.table.Row;
import com.tutorials.indexing.table.RowGenerator;
import com.tutorials.indexing.table.Schema;
import com.tutorials.indexing.table.StandardIndexes;
import com.tutorials.indexing.table.Table;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The table keeps every index in step with its rows; partial and covering indexes hold what
 * they should; online builds stay correct with concurrent writes and crashes; rebuilds remove
 * bloat; every extra index costs writers pages.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class TableAndBuildTest {

    private static Table table(int rows, int poolPages) {
        Table t = new Table("orders", new BufferPool(new PageStore(4096), poolPages));
        RowGenerator g = new RowGenerator(5, 1_000);
        for (int i = 0; i < rows; i++) {
            t.insert(g.next(t.nextId()));
        }
        return t;
    }

    @Test
    void insertsUpdatesAndDeletesKeepEveryIndexConsistent() {
        Table t = table(5_000, 1 << 20);
        for (IndexDef d : StandardIndexes.eight()) {
            t.createIndex(d);
        }
        t.createIndex(IndexDef.on("orders_pending", "createdAt").where("status", Schema.PENDING));
        SplittableRandom r = new SplittableRandom(6);
        RowGenerator g = new RowGenerator(7, 1_000);
        for (int i = 0; i < 3_000; i++) {
            switch (r.nextInt(3)) {
                case 0 -> t.insert(g.next(t.nextId()));
                case 1 -> t.delete(1 + r.nextInt((int) t.nextId() - 1));
                default -> {
                    long id = 1 + r.nextInt((int) t.nextId() - 1);
                    if (t.get(id) != null) {
                        t.update(id, r.nextBoolean() ? "status" : "userId", r.nextInt(4));
                    }
                }
            }
        }
        for (Table.Index idx : t.indexes()) {
            assertNull(t.verifyIndex(idx.def().name()));
        }
    }

    @Test
    void aPartialIndexHoldsOnlyMatchingRows() {
        Table t = table(10_000, 1 << 20);
        t.createIndex(IndexDef.on("orders_pending", "createdAt").where("status", Schema.PENDING));
        long pending = t.rowsWithoutIo().stream().filter(x -> x.value("status") == Schema.PENDING).count();
        assertEquals(pending, t.index("orders_pending").tree().stats().entries());
        assertTrue(pending < 1_200, "about 8% of orders are pending");
        Row r = t.rowsWithoutIo().stream().filter(x -> x.value("status") == 0).findFirst().orElseThrow();
        t.update(r.id(), "status", Schema.PENDING);
        assertEquals(pending + 1, t.index("orders_pending").tree().stats().entries());
        assertNull(t.verifyIndex("orders_pending"));
    }

    @Test
    void anIncludedColumnIsKeptCurrentOnUpdate() {
        Table t = table(1_000, 1 << 20);
        IndexDef def = IndexDef.on("orders_user_created", "userId", "createdAt").including("amount");
        t.createIndex(def);
        Row r = t.get(10);
        t.update(10, "amount", 123);
        Table.Entry e = (Table.Entry) t.index(def.name()).tree().get(def.key(r.with("amount", 123)));
        assertEquals(123, e.include()[0]);
    }

    @Test
    void everySecondaryIndexAddsAnIndexEntryToEveryInsert() {
        for (int n : new int[] {0, 3, 8}) {
            Table t = table(1_000, 1 << 20);
            for (IndexDef d : StandardIndexes.first(n)) {
                t.createIndex(d);
            }
            long before = t.indexEntryWrites();
            t.insert(new RowGenerator(8, 1_000).next(t.nextId()));
            assertEquals(n + 1, t.indexEntryWrites() - before, n + " secondary indexes");
        }
    }

    @Test
    void anOnlineBuildWithConcurrentWritesEndsConsistent() {
        Table t = table(20_000, 1 << 20);
        IndexDef def = IndexDef.on("orders_seller_status", "sellerId", "status");
        IndexBuild b = t.startOnlineBuild(def, 1_000, true);
        assertEquals(Table.IndexState.BUILDING, t.index(def.name()).state());
        SplittableRandom r = new SplittableRandom(9);
        RowGenerator g = new RowGenerator(10, 1_000);
        while (b.phase() != IndexBuild.Phase.READY) {
            for (int i = 0; i < 300; i++) {
                switch (r.nextInt(4)) {
                    case 0, 1 -> t.insert(g.next(t.nextId()));
                    case 2 -> t.delete(1 + r.nextInt((int) t.nextId() - 1));
                    default -> {
                        long id = 1 + r.nextInt((int) t.nextId() - 1);
                        if (t.get(id) != null) {
                            t.update(id, "sellerId", 1 + r.nextInt(500));
                        }
                    }
                }
            }
            b.step();
        }
        assertEquals(Table.IndexState.READY, t.index(def.name()).state());
        assertTrue(b.logged() > 1_000);
        assertNull(t.verifyIndex(def.name()));
        assertEquals(t.rowCount(), t.index(def.name()).tree().stats().entries());
    }

    @Test
    void theCatchUpAppliesTheLogInBoundedStepsAndOnlyTheLastOneMakesTheIndexReady() {
        Table t = table(2_000, 1 << 20);
        IndexBuild b = t.startOnlineBuild(IndexDef.on("orders_product", "productId"), 1_000, true);
        b.step();
        b.step();
        RowGenerator g = new RowGenerator(11, 1_000);
        for (int i = 0; i < 2_500; i++) {
            t.insert(g.next(t.nextId()));
        }
        assertEquals(IndexBuild.Phase.CATCH_UP, b.step()); // backfill done, catch-up starts
        int steps = 0;
        while (b.step() != IndexBuild.Phase.READY) {
            steps++;
        }
        assertTrue(steps >= 1, "2,500 changes need more than one 1,000-change step");
        assertTrue(b.finalCatchUp() <= 1_000);
        assertNull(t.verifyIndex("orders_product"));
    }

    @Test
    void aCrashMidBatchRepeatsThatBatchHarmlessly() {
        Table t = table(5_000, 1 << 20);
        IndexBuild b = t.startOnlineBuild(IndexDef.on("orders_product", "productId"), 1_000, true);
        b.step();
        b.crashMidBatch(400);
        b.crashMidBatch(700);
        b.runToCompletion();
        assertEquals(2, b.crashes());
        assertEquals(5_000, t.index("orders_product").tree().stats().entries());
        assertNull(t.verifyIndex("orders_product"));
    }

    @Test
    void aRebuildGivesBloatedPagesBack() {
        Table t = table(20_000, 1 << 20);
        t.createIndex(IndexDef.on("orders_amount", "amount"));
        long full = t.index("orders_amount").tree().stats().leafPages();
        SplittableRandom r = new SplittableRandom(12);
        for (long id = 1; id <= 20_000; id++) {
            if (r.nextInt(10) != 0) {
                t.delete(id);
            }
        }
        assertTrue(t.index("orders_amount").tree().stats().leafPages() > full * 0.9);
        Table.BuildReport rb = t.rebuild("orders_amount");
        long after = t.index("orders_amount").tree().stats().leafPages();
        assertTrue(after < full / 8, after + " of " + full);
        assertEquals(t.rowCount(), rb.entries());
        assertNull(t.verifyIndex("orders_amount"));
    }

    @Test
    void indexDefinitionsAreValidated() {
        assertThrows(IllegalArgumentException.class, () -> IndexDef.on("bad name", "userId"));
        assertThrows(IllegalArgumentException.class, () -> IndexDef.on("x", "nope"));
        assertThrows(IllegalArgumentException.class, () -> IndexDef.on("x", "userId", "userId"));
        assertThrows(IllegalArgumentException.class, () -> IndexDef.on("x", "userId").including("userId"));
        Table t = table(10, 64);
        t.createIndex(IndexDef.on("x", "userId"));
        assertThrows(IllegalArgumentException.class, () -> t.createIndex(IndexDef.on("x", "amount")));
        assertThrows(IllegalArgumentException.class, () -> t.dropIndex("orders_pkey"));
    }

    @Test
    void progressIsOneOnlyWhenTheIndexIsReady() {
        Table t = table(1_000, 1 << 20);
        IndexBuild b = t.startOnlineBuild(IndexDef.on("orders_product", "productId"), 1_000, true);
        RowGenerator g = new RowGenerator(11, 1_000);
        for (int i = 0; i < 2_500; i++) {
            t.insert(g.next(t.nextId()));
        }
        assertEquals(IndexBuild.Phase.CATCH_UP, b.step());
        assertTrue(b.progress() < 1, "2,500 changes are still in the log: " + b.progress());
        b.runToCompletion();
        assertEquals(1.0, b.progress());
        for (long id = 3_001; id <= 3_500; id++) {
            t.delete(id); // the backfill's cursor cannot reach the snapshot any more
        }
        IndexBuild second = t.startOnlineBuild(IndexDef.on("orders_country", "country"), 1_000, true);
        second.runToCompletion();
        assertEquals(1.0, second.progress());
        IndexBuild empty = table(0, 64).startOnlineBuild(IndexDef.on("x", "country"), 10, true);
        assertTrue(empty.progress() < 1);
    }
}
