package com.tutorials.indexing.examples;

import com.tutorials.indexing.btree.BPlusTree;
import com.tutorials.indexing.btree.Key;
import com.tutorials.indexing.storage.BufferPool;
import com.tutorials.indexing.storage.PageStore;
import com.tutorials.indexing.support.Hashing;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;

/**
 * Example 5: where inserts land in a B+ tree keyed by the row id, for three kinds of id.
 *
 * <ul>
 *   <li><b>Sequential</b> (an auto-increment or a time-ordered id): every insert goes to the
 *       rightmost leaf. Pages stay 90% full and the working set is one page, but every writer
 *       wants that one page (a latch hot spot), and in a range-partitioned cluster every insert
 *       goes to the last shard.</li>
 *   <li><b>Random</b> (a random UUID): inserts spread over every leaf. No hot page, but every
 *       insert needs a random leaf in memory (buffer misses once the index outgrows memory),
 *       leaves split at random and end about 69% full, and ids close in time are far apart.</li>
 *   <li><b>Hashed prefix</b> (key = (hash(id) mod 16, id)): 16 append points. Inserts spread over
 *       16 rightmost leaves and 16 shards, pages stay full, but a range of ids is now 16 seeks.</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
final class HotPagesExperiment {

    /** The three key shapes. */
    enum KeyKind {
        SEQUENTIAL, RANDOM_UUID, HASHED_PREFIX_16
    }

    static final int INSERTS = 100_000;
    static final int WINDOW = 64;
    static final int BUCKETS = 16;

    private HotPagesExperiment() {
    }

    static Key key(KeyKind kind, long id, SplittableRandom rng) {
        return switch (kind) {
            case SEQUENTIAL -> Key.of(id);
            case RANDOM_UUID -> Key.of(rng.nextLong(), rng.nextLong());
            case HASHED_PREFIX_16 -> Key.of(Hashing.bucket(id, BUCKETS), id);
        };
    }

    static Object hotPages() {
        List<Object> out = new ArrayList<>();
        for (KeyKind kind : KeyKind.values()) {
            out.add(run(kind));
        }
        return out;
    }

    static Map<String, Object> run(KeyKind kind) {
        PageStore store = new PageStore(4096);
        BufferPool pool = new BufferPool(store, 1 << 20);
        BPlusTree t = new BPlusTree(BPlusTree.Config.of("pk", 16, 84), pool);
        SplittableRandom rng = new SplittableRandom(31);
        // First half: load. The pool then shrinks to 10% of the tree, as when an index outgrows memory.
        long id = 1;
        for (; id <= INSERTS / 2; id++) {
            t.put(key(kind, id, rng), id);
        }
        pool.resize((int) Math.max(16, (t.stats().leafPages() + t.stats().innerPages()) / 10));
        pool.checkpoint();
        long missesBefore = pool.misses();
        long writesBefore = store.writes();
        Map<Long, Integer> perPage = new HashMap<>();
        long windows = 0;
        long distinctSum = 0;
        long hottestSum = 0;
        // range-partitioned cluster: 16 shards by key range, split points from the loaded keys
        List<Key> splits = new ArrayList<>();
        List<Key> all = t.keysWithoutIo();
        for (int s = 1; s < BUCKETS; s++) {
            splits.add(all.get(s * all.size() / BUCKETS));
        }
        long[] perShard = new long[BUCKETS];
        for (int i = 0; i < INSERTS / 2; i++, id++) {
            Key k = key(kind, id, rng);
            t.put(k, id);
            perPage.merge(t.lastLeaf(), 1, Integer::sum);
            int shard = 0;
            while (shard < splits.size() && k.compareTo(splits.get(shard)) >= 0) {
                shard++;
            }
            perShard[shard]++;
            if ((i + 1) % WINDOW == 0) {
                windows++;
                distinctSum += perPage.size();
                hottestSum += perPage.values().stream().mapToInt(Integer::intValue).max().orElse(0);
                perPage.clear();
            }
            if ((i + 1) % 1_000 == 0) {
                pool.checkpoint();
            }
        }
        pool.checkpoint();
        long hottestShard = 0;
        for (long n : perShard) {
            hottestShard = Math.max(hottestShard, n);
        }
        BPlusTree.Stats s = t.stats();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("keys", kind.name().toLowerCase());
        m.put("leafPagesPer64Inserts", StorageExamples.round(distinctSum / (double) windows, 2));
        m.put("hottestLeafShareOf64Inserts", StorageExamples.round(hottestSum / (double) (windows * WINDOW), 3));
        m.put("diskReadsPerInsertWithPoolAt10Percent",
                StorageExamples.round((pool.misses() - missesBefore) / (double) (INSERTS / 2), 3));
        m.put("pageWritesPerInsert", StorageExamples.round((store.writes() - writesBefore) / (double) (INSERTS / 2), 3));
        m.put("leafFill", StorageExamples.round(s.leafFill(), 3));
        m.put("leafPages", s.leafPages());
        m.put("hottestShardShareRangePartitioned16", StorageExamples.round(hottestShard / (double) (INSERTS / 2), 3));
        m.put("seeksToReadIdsInCreationOrder", switch (kind) {
            case SEQUENTIAL -> "1 (one range scan)";
            case HASHED_PREFIX_16 -> "16 (one range scan per prefix, merged)";
            case RANDOM_UUID -> "one per row (needs a separate index on a time column)";
        });
        return m;
    }
}
