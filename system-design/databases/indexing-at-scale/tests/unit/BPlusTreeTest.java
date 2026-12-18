package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.indexing.btree.BPlusTree;
import com.tutorials.indexing.btree.Key;
import com.tutorials.indexing.storage.BufferPool;
import com.tutorials.indexing.storage.PageStore;
import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import java.util.TreeMap;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The B+ tree against a {@link TreeMap}, and its page-level behaviour: splits, the append rule,
 * fill factor, merges, range scans and their page counts.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class BPlusTreeTest {

    private static BPlusTree tree(BPlusTree.Config cfg, int poolPages) {
        return new BPlusTree(cfg, new BufferPool(new PageStore(4096), poolPages));
    }

    private static BPlusTree.Config cfg() {
        return BPlusTree.Config.of("t", 16, 84);
    }

    @ParameterizedTest(name = "merge threshold {0}, append split {1}")
    @CsvSource({"0.0,true", "0.0,false", "0.4,true", "0.4,false"})
    void randomInsertsAndDeletesMatchATreeMap(double threshold, boolean append) {
        BPlusTree t = tree(cfg().withMergeThreshold(threshold).withAppendSplit(append), 64);
        TreeMap<Long, Long> ref = new TreeMap<>();
        SplittableRandom r = new SplittableRandom(1);
        for (int i = 0; i < 60_000; i++) {
            long k = r.nextInt(20_000);
            if (r.nextInt(3) == 0) {
                assertEquals(ref.remove(k) != null, t.remove(Key.of(k)));
            } else {
                assertEquals(!ref.containsKey(k), t.put(Key.of(k), (long) i));
                ref.put(k, (long) i);
            }
        }
        assertNull(t.check());
        assertEquals(ref.size(), t.size());
        for (long k = 0; k < 20_000; k += 3) {
            assertEquals(ref.get(k), t.get(Key.of(k)));
        }
        List<Long> got = new ArrayList<>();
        t.scan(Key.of(5_000), Key.of(6_000), Integer.MAX_VALUE, (k, v) -> got.add(k.part(0)));
        assertEquals(new ArrayList<>(ref.subMap(5_000L, true, 6_000L, true).keySet()), got);
        for (long k : new ArrayList<>(ref.keySet())) {
            assertTrue(t.remove(Key.of(k)));
        }
        assertNull(t.check());
        assertEquals(0, t.size());
    }

    @Test
    void theAppendRuleKeepsSequentialPagesAtTheFillFactor() {
        BPlusTree append = tree(cfg(), 1 << 20);
        BPlusTree half = tree(cfg().withAppendSplit(false), 1 << 20);
        for (int i = 0; i < 20_000; i++) {
            append.put(Key.of(i), i);
            half.put(Key.of(i), i);
        }
        assertEquals(0.9, append.stats().leafFill(), 0.02);
        assertEquals(0.5, half.stats().leafFill(), 0.03);
        assertTrue(half.stats().leafPages() > 1.6 * append.stats().leafPages());
    }

    @Test
    void severalAppendPointsAlsoStayFullThanksToTheInsertDirection() {
        BPlusTree t = tree(cfg(), 1 << 20);
        for (long id = 1; id <= 40_000; id++) {
            t.put(Key.of(id % 16, id), id);
        }
        assertNull(t.check());
        assertTrue(t.stats().leafFill() > 0.8, "fill " + t.stats().leafFill());
    }

    @Test
    void randomInsertsLeavePagesAboutTwoThirdsFull() {
        BPlusTree t = tree(cfg(), 1 << 20);
        SplittableRandom r = new SplittableRandom(2);
        for (int i = 0; i < 50_000; i++) {
            t.put(Key.of(r.nextLong()), i);
        }
        assertEquals(Math.log(2), t.stats().leafFill(), 0.03); // the classic ln 2 = 69%
    }

    @Test
    void bulkLoadFillsPagesToTheFillFactorAndLeavesRoomForInserts() {
        List<Key> keys = new ArrayList<>();
        List<Object> vals = new ArrayList<>();
        for (int i = 0; i < 37_000; i++) {
            keys.add(Key.of(i * 10L));
            vals.add(i);
        }
        BPlusTree full = tree(cfg().withFillFactor(1.0), 1 << 20);
        BPlusTree roomy = tree(cfg().withFillFactor(0.7), 1 << 20);
        full.bulkLoad(keys, vals);
        roomy.bulkLoad(keys, vals);
        assertEquals(1_000, full.stats().leafPages());
        assertEquals(1.0, full.stats().leafFill(), 1e-9);
        assertEquals(0.7, roomy.stats().leafFill(), 0.01);
        SplittableRandom r = new SplittableRandom(3);
        for (int i = 0; i < 5_000; i++) {
            long k = r.nextLong(370_000);
            full.put(Key.of(k), i);
            roomy.put(Key.of(k), i);
        }
        assertTrue(full.stats().splits() > 50 * Math.max(1, roomy.stats().splits()),
                full.stats().splits() + " vs " + roomy.stats().splits());
        assertNull(full.check());
        assertNull(roomy.check());
    }

    @Test
    void aPointLookupReadsOnePagePerLevelAndARangeScanWalksTheLeaves() {
        PageStore store = new PageStore(4096);
        BufferPool pool = new BufferPool(store, 1 << 20);
        BPlusTree t = new BPlusTree(cfg(), pool);
        for (int i = 0; i < 100_000; i++) {
            t.put(Key.of(i), i);
        }
        assertEquals(3, t.stats().height());
        BufferPool.Snapshot before = pool.snapshot();
        t.get(Key.of(54_321));
        assertEquals(3, pool.snapshot().minus(before).logical());
        before = pool.snapshot();
        int rows = t.scan(Key.of(10_000), null, 3_300, (k, v) -> true);
        assertEquals(3_300, rows);
        long pages = pool.snapshot().minus(before).logical();
        // 3,300 entries at 33 per leaf: about 100 leaves plus the descent
        assertTrue(pages >= 100 && pages <= 104, "pages " + pages);
    }

    @Test
    void deletesWithoutMergingLeaveBloatAndMergingKeepsPagesHalfFull() {
        BPlusTree bloat = tree(cfg(), 1 << 20);
        BPlusTree merge = tree(cfg().withMergeThreshold(0.4), 1 << 20);
        SplittableRandom r = new SplittableRandom(4);
        List<Long> keys = new ArrayList<>();
        for (int i = 0; i < 30_000; i++) {
            long k = r.nextLong();
            keys.add(k);
            bloat.put(Key.of(k), i);
            merge.put(Key.of(k), i);
        }
        long pagesBefore = bloat.stats().leafPages();
        for (int i = 0; i < keys.size(); i++) {
            if (i % 10 != 0) {
                bloat.remove(Key.of(keys.get(i)));
                merge.remove(Key.of(keys.get(i)));
            }
        }
        assertTrue(bloat.stats().leafPages() > 0.9 * pagesBefore, "almost no page is fully empty");
        assertTrue(bloat.stats().leafFill() < 0.1);
        assertTrue(merge.stats().leafFill() >= 0.4);
        assertTrue(merge.stats().merges() > 0);
        assertNull(merge.check());
        assertNull(bloat.check());
    }

    @Test
    void replacingAValueIsNotANewEntry() {
        BPlusTree t = tree(cfg(), 16);
        assertTrue(t.put(Key.of(1), "a"));
        assertFalse(t.put(Key.of(1), "b"));
        assertEquals("b", t.get(Key.of(1)));
        assertEquals(1, t.size());
    }

    @Test
    void compositeKeysSortColumnByColumnAndAPrefixFindsAllOfIt() {
        BPlusTree t = tree(cfg(), 64);
        for (long user = 1; user <= 50; user++) {
            for (long ts = 0; ts < 20; ts++) {
                t.put(Key.of(user, ts), user * 100 + ts);
            }
        }
        List<Long> got = new ArrayList<>();
        t.scan(Key.of(7), Key.upperBound(2, 7), Integer.MAX_VALUE, (k, v) -> got.add(k.part(1)));
        assertEquals(20, got.size());
        List<Long> ranged = new ArrayList<>();
        t.scan(Key.of(7, 5), Key.upperBound(2, 7, 9), Integer.MAX_VALUE, (k, v) -> ranged.add(k.part(1)));
        assertEquals(List.of(5L, 6L, 7L, 8L, 9L), ranged);
    }
}
