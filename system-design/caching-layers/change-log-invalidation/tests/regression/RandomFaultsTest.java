package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.changelog.cache.CacheNode;
import com.tutorials.changelog.cache.CacheUnavailableException;
import com.tutorials.changelog.cache.Delete;
import com.tutorials.changelog.db.CacheKeys;
import com.tutorials.changelog.db.Change;
import com.tutorials.changelog.db.Snapshot;
import com.tutorials.changelog.examples.World;
import com.tutorials.changelog.invalidation.Invalidator;
import com.tutorials.changelog.invalidation.Invalidator.Overflow;
import com.tutorials.changelog.invalidation.Invalidator.SavePoint;
import com.tutorials.changelog.support.CrashPlan;
import com.tutorials.changelog.support.SimulatedCrash;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Seeded random histories of everything that can happen at once: writes, fills that arrive long
 * after their read, app deletes in any order, evictions, expiry, cut and restarted cache nodes,
 * a log cut short, and an invalidator that dies at a random step. When the dust settles, the slow
 * fills that are still on their way arrive as well, and no cached key may be old.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class RandomFaultsTest {

    /** One system and what is under way in it. */
    private static final class History {

        private record SlowFill(String key, Snapshot row) {
        }

        private final Random random;
        private final World w;
        private final List<SlowFill> onTheirWay = new ArrayList<>();
        private final List<Delete> appDeletes = new ArrayList<>();
        private int crashes;

        History(long seed) {
            random = new Random(seed);
            // Everything is tiny, so that evictions, overflows and expiries happen all the time.
            CacheNode.Config node = new CacheNode.Config(1 + random.nextInt(6), 1 + random.nextInt(4), 40_000, 15_000,
                    true, true);
            Invalidator.Config config = Invalidator.Config.standard()
                    .batching(1 + random.nextInt(4), random.nextInt(3) * 1_000).reading(1 + random.nextInt(5), 1_000)
                    .saving(random.nextInt(3) * 1_000, SavePoint.AFTER_ACK)
                    .hinting(random.nextInt(6), Overflow.FLUSH_NODE);
            w = new World(2, 2, node, config);
        }

        private String anyKey() {
            return random.nextInt(3) == 0 ? CacheKeys.category("c" + random.nextInt(2))
                    : CacheKeys.item("p" + random.nextInt(8));
        }

        private void arrive(SlowFill fill) {
            try {
                if (fill.row().value() != null) {
                    w.cluster.owner(fill.key()).fill(fill.key(), fill.row().value(), fill.row().version(),
                            w.clock.micros());
                }
            } catch (CacheUnavailableException away) {
                assertTrue(w.cluster.nodes().stream().anyMatch(n -> !n.isOpen() || !n.isReachable()));
            }
        }

        private void step() {
            CacheNode node = w.cluster.nodes().get(random.nextInt(2));
            switch (random.nextInt(20)) {
                case 0, 1, 2, 3 -> {
                    Change change = w.put("p" + random.nextInt(8), "c" + random.nextInt(2), "v" + w.db.version());
                    CacheKeys.of(change).forEach(k -> appDeletes.add(new Delete(k, change.version())));
                }
                case 4 -> w.db.delete("p" + random.nextInt(8));
                case 5, 6, 7 -> {
                    String key = anyKey();
                    onTheirWay.add(new SlowFill(key, w.db.read(key)));
                }
                case 8, 9, 10 -> {
                    if (!onTheirWay.isEmpty()) {
                        arrive(onTheirWay.remove(random.nextInt(onTheirWay.size())));
                    }
                }
                case 11 -> w.app.read(anyKey());
                case 12 -> {
                    if (!appDeletes.isEmpty()) {
                        Delete d = appDeletes.remove(random.nextInt(appDeletes.size()));
                        if (w.cluster.owner(d.key()).isReachable()) {
                            w.cluster.owner(d.key()).delete(d, w.clock.micros());
                        }
                    }
                }
                case 13 -> node.cut();
                case 14 -> node.heal();
                case 15 -> {
                    if (random.nextInt(4) == 0) {
                        node.restart();
                    } else if (random.nextInt(4) == 0) {
                        w.db.log(0).truncateBefore(w.db.log(0).next());
                    }
                }
                default -> {
                    w.clock.advance(random.nextInt(3_000));
                    pumpOrReplace();
                }
            }
        }

        private void pumpOrReplace() {
            try {
                w.invalidator.pump(w.clock.micros());
            } catch (SimulatedCrash crash) {
                crashes++;
                w.startInvalidator(CrashPlan.atStep(1 + random.nextInt(60)));
            }
        }

        int run() {
            w.startInvalidator(CrashPlan.atStep(1 + random.nextInt(60)));
            for (int i = 0; i < 400; i++) {
                step();
            }
            w.cluster.nodes().forEach(CacheNode::heal);
            w.startInvalidator(CrashPlan.none());
            w.settle();
            w.clock.advance(5_000);
            w.settle();
            assertEquals(List.of(), w.staleKeys(), "after the replay");
            w.cluster.nodes().forEach(n -> assertTrue(n.isOpen(), n.id() + " serves again"));
            onTheirWay.forEach(this::arrive);
            assertEquals(List.of(), w.staleKeys(), "after the last slow fills");
            return crashes;
        }
    }

    @Test
    void noHistoryOfFaultsLeavesAnOldValueBehind() {
        int crashed = 0;
        for (int seed = 1; seed <= 2_000; seed++) {
            try {
                crashed += new History(seed).run();
            } catch (AssertionError e) {
                throw new AssertionError("seed " + seed + ": " + e.getMessage(), e);
            }
        }
        assertTrue(crashed > 2_000, "the histories must really contain crashes: " + crashed);
    }
}
