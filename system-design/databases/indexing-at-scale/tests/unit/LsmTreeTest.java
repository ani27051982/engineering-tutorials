package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.indexing.btree.Key;
import com.tutorials.indexing.lsm.BloomFilter;
import com.tutorials.indexing.lsm.LsmTree;
import com.tutorials.indexing.storage.BufferPool;
import com.tutorials.indexing.storage.PageStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.TreeMap;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * The LSM tree against a {@link TreeMap}, and its amplification: levelled compaction rewrites
 * more and keeps less garbage than tiered; Bloom filters skip tables; the WAL survives a crash.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class LsmTreeTest {

    private static LsmTree lsm(LsmTree.Compaction c, int memtable) {
        BufferPool pool = new BufferPool(new PageStore(4096), 256);
        return new LsmTree(c == LsmTree.Compaction.LEVELED ? LsmTree.Config.leveled("l", 16, 84, memtable)
                : LsmTree.Config.tiered("l", 16, 84, memtable), pool);
    }

    @ParameterizedTest
    @EnumSource(LsmTree.Compaction.class)
    void putsDeletesGetsAndScansMatchATreeMap(LsmTree.Compaction c) {
        LsmTree t = lsm(c, 500);
        TreeMap<Long, Long> ref = new TreeMap<>();
        SplittableRandom r = new SplittableRandom(1);
        for (int i = 0; i < 60_000; i++) {
            long k = r.nextInt(10_000);
            if (r.nextInt(4) == 0) {
                t.delete(Key.of(k));
                ref.remove(k);
            } else {
                t.put(Key.of(k), (long) i);
                ref.put(k, (long) i);
            }
            if (i % 5_000 == 0) {
                long probe = r.nextInt(10_000);
                assertEquals(ref.get(probe), t.get(Key.of(probe)));
            }
        }
        for (long k = 0; k < 10_000; k += 7) {
            assertEquals(ref.get(k), t.get(Key.of(k)), "key " + k);
        }
        List<Long> got = new ArrayList<>();
        List<Object> vals = new ArrayList<>();
        t.scan(Key.of(2_000), Key.of(2_500), Integer.MAX_VALUE, (k, v) -> {
            got.add(k.part(0));
            vals.add(v);
            return true;
        });
        Map<Long, Long> expected = ref.subMap(2_000L, true, 2_500L, true);
        assertEquals(new ArrayList<>(expected.keySet()), got);
        assertEquals(new ArrayList<>(expected.values()), vals);
        List<Long> limited = new ArrayList<>();
        t.scan(Key.of(0), Key.of(9_999), 10, (k, v) -> limited.add(k.part(0)));
        assertEquals(new ArrayList<>(ref.keySet()).subList(0, 10), limited);
        assertEquals(ref.size(), t.liveEntries());
    }

    @Test
    void levelledRewritesMoreButKeepsLessThanTiered() {
        LsmTree lev = lsm(LsmTree.Compaction.LEVELED, 1_000);
        LsmTree tier = lsm(LsmTree.Compaction.TIERED, 1_000);
        SplittableRandom r = new SplittableRandom(2);
        for (int i = 0; i < 100_000; i++) {
            Key k = Key.of(r.nextLong(30_000));
            lev.put(k, i);
            tier.put(k, i);
        }
        lev.flush();
        tier.flush();
        LsmTree.Stats l = lev.stats();
        LsmTree.Stats t = tier.stats();
        assertTrue(l.writeAmplification() > t.writeAmplification() * 1.5,
                l.writeAmplification() + " vs " + t.writeAmplification());
        assertTrue(l.spaceAmplification() < t.spaceAmplification(),
                l.spaceAmplification() + " vs " + t.spaceAmplification());
        assertTrue(l.writeAmplification() > 1 && t.writeAmplification() > 1);
    }

    @Test
    void bloomFiltersSkipMostTablesForAbsentKeys() {
        LsmTree t = lsm(LsmTree.Compaction.TIERED, 1_000);
        for (int i = 0; i < 20_000; i++) {
            t.put(Key.of(i * 2L), i);
        }
        t.flush();
        long skipsBefore = t.stats().bloomSkips();
        for (int i = 0; i < 2_000; i++) {
            assertNull(t.get(Key.of(i * 2L + 1)));
        }
        LsmTree.Stats s = t.stats();
        assertTrue(s.bloomSkips() - skipsBefore > 1_900, "skips " + (s.bloomSkips() - skipsBefore));
        assertTrue(s.bloomFalsePositives() < 100);
    }

    @Test
    void bloomFilterFalsePositiveRateMatchesTheory() {
        for (int bits : new int[] {6, 10}) {
            BloomFilter f = new BloomFilter(50_000, bits);
            for (int i = 0; i < 50_000; i++) {
                f.add(Key.of(i));
            }
            for (int i = 0; i < 50_000; i++) {
                assertTrue(f.mightContain(Key.of(i)), "no false negatives");
            }
            int fp = 0;
            for (int i = 0; i < 100_000; i++) {
                if (f.mightContain(Key.of(10_000_000L + i))) {
                    fp++;
                }
            }
            double theory = BloomFilter.expectedFalsePositiveRate(bits);
            assertEquals(theory, fp / 100_000.0, theory * 0.25, "bits " + bits);
        }
    }

    @Test
    void theWalKeepsTheMemtableAcrossACrash() {
        LsmTree.Config cfg = LsmTree.Config.leveled("w", 16, 84, 1_000);
        LsmTree with = new LsmTree(cfg, new BufferPool(new PageStore(4096), 64));
        LsmTree without = new LsmTree(cfg.withWal(false), new BufferPool(new PageStore(4096), 64));
        for (int i = 0; i < 1_500; i++) {
            with.put(Key.of(i), i);
            without.put(Key.of(i), i);
        }
        assertEquals(0, with.crash());
        assertEquals(500, without.crash());
        assertEquals(1_499, with.get(Key.of(1_499)));
        assertNull(without.get(Key.of(1_499)));
        assertEquals(999, without.get(Key.of(999)));
    }

    @Test
    void aKeyInTheMemtableNeedsNoPageRead() {
        BufferPool pool = new BufferPool(new PageStore(4096), 64);
        LsmTree t = new LsmTree(LsmTree.Config.leveled("m", 16, 84, 1_000), pool);
        t.put(Key.of(1), "x");
        BufferPool.Snapshot before = pool.snapshot();
        assertEquals("x", t.get(Key.of(1)));
        assertEquals(0, pool.snapshot().minus(before).logical());
    }

    @ParameterizedTest
    @EnumSource(LsmTree.Compaction.class)
    void aRangeThatEndsBeforeItStartsIsEmpty(LsmTree.Compaction c) {
        LsmTree t = lsm(c, 100);
        for (int i = 0; i < 250; i++) {
            t.put(Key.of(i), i);
        }
        assertEquals(0, t.scan(Key.of(50), Key.of(10), 10, (k, v) -> true));
    }

    @Test
    void theWalReplayRestoresTheNewestValueAndTheDeletes() {
        LsmTree t = lsm(LsmTree.Compaction.LEVELED, 1_000);
        for (int i = 0; i < 1_000; i++) {
            t.put(Key.of(i), "flushed"); // the 1,000th write flushes the memtable
        }
        t.put(Key.of(1), "old");
        t.put(Key.of(1), "new");
        t.delete(Key.of(2));
        assertEquals(0, t.crash());
        assertEquals("new", t.get(Key.of(1)));
        assertNull(t.get(Key.of(2)), "the tombstone was in the log too");
        assertEquals("flushed", t.get(Key.of(3)));
        t.put(Key.of(1), "after the restart");
        assertEquals("after the restart", t.get(Key.of(1)));
    }

    @Test
    void aFewKeysWrittenAgainAndAgainStillEmptyTheLog() {
        LsmTree t = lsm(LsmTree.Compaction.TIERED, 100);
        for (int i = 0; i < 1_000; i++) {
            t.put(Key.of(i % 3), i);
        }
        assertTrue(t.stats().flushedBytes() > 0, "the memtable never fills with 3 keys, so the log's length flushes it");
        assertEquals(0, t.crash());
        assertEquals(999, t.get(Key.of(0)));
    }
}
