package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.degradation.backend.Backends;
import com.tutorials.degradation.backend.Fault;
import com.tutorials.degradation.backend.FaultSchedule;
import com.tutorials.degradation.core.Config;
import com.tutorials.degradation.core.FeatureFlags;
import com.tutorials.degradation.core.Hashing;
import com.tutorials.degradation.core.Levels;
import com.tutorials.degradation.core.Rand;
import com.tutorials.degradation.core.Router;
import com.tutorials.degradation.core.ServiceQueue;
import com.tutorials.degradation.core.StaleCache;
import com.tutorials.degradation.core.WritePathMonitor;
import com.tutorials.degradation.model.Criticality;
import com.tutorials.degradation.model.Dependency;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The small pieces: the stale cache, brownout levels, kill switches, the router, the
 * write-path monitor, hashing, the fluid queue and the classification itself.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class CoreTest {

    @Test
    void theStaleCacheHonoursItsBoundAndNeverLetsALateAnswerOverwriteANewerOne() {
        StaleCache c = new StaleCache(2);
        c.put("a", 1, 100);
        assertEquals(1, c.get("a", 150, 100).value());
        assertNull(c.get("a", 300, 100), "200 old is past a bound of 100");
        assertEquals(1, c.tooOld());
        c.put("a", 2, 50); // a slow answer produced earlier than what we hold
        assertEquals(1, c.peek("a").value());
        c.put("a", 3, 400);
        assertEquals(3, c.peek("a").value());
        assertNull(c.get("missing", 0, 100));
        assertEquals(1, c.misses());
    }

    @Test
    void theStaleCacheEvictsTheLeastRecentlyUsed() {
        StaleCache c = new StaleCache(2);
        c.put("a", 1, 0);
        c.put("b", 2, 0);
        c.get("a", 0, 10);
        c.put("c", 3, 0);
        assertEquals(2, c.size());
        assertNull(c.peek("b"));
        assertEquals(1, c.peek("a").value());
    }

    @Test
    void eachBrownoutLevelDropsMoreOptionalWidgetsAndNeverACriticalOne() {
        for (Dependency d : Dependency.PAGE) {
            assertFalse(Levels.dropped(0, d));
            if (Levels.dropped(1, d)) {
                assertTrue(Levels.dropped(2, d), d.label());
            }
            if (Levels.dropped(2, d)) {
                assertEquals(Criticality.OPTIONAL, d.criticality(), d.label());
            }
            assertTrue(Levels.dropped(3, d));
        }
        assertTrue(Levels.dropped(1, Dependency.ADS));
        assertFalse(Levels.dropped(2, Dependency.SHIPPING));
        assertEquals(4, Levels.describe().size());
    }

    @Test
    void killSwitchesWorkPerRegionAndARegionSettingWins() {
        FeatureFlags f = new FeatureFlags();
        assertTrue(f.enabled(Dependency.ADS, "eu"));
        f.set(Dependency.ADS, null, false);
        assertFalse(f.enabled(Dependency.ADS, "us"));
        f.set(Dependency.ADS, "us", true);
        assertTrue(f.enabled(Dependency.ADS, "us"));
        assertFalse(f.enabled(Dependency.ADS, "eu"));
        assertEquals(Map.of("ads", false, "ads@us", true), f.snapshot());
        f.clear();
        assertTrue(f.enabled(Dependency.ADS, "eu"));
    }

    @Test
    void theRouterSplitsAnEvacuatedRegionByWeight() {
        Router r = new Router(List.of("eu", "us", "ap"));
        assertEquals("ap", r.route("ap", 0.99));
        r.evacuate("ap", Map.of("eu", 1.0, "us", 3.0));
        int us = 0;
        for (int i = 0; i < 1_000; i++) {
            if (r.route("ap", i / 1_000.0).equals("us")) {
                us++;
            }
        }
        assertEquals(750, us);
        assertThrows(IllegalArgumentException.class, () -> r.evacuate("ap", Map.of("ap", 1.0)));
        r.reset();
        assertEquals("ap", r.route("ap", 0.5));
    }

    @Test
    void evacuatingARegionAlsoMovesTheUsersItTookOverEarlier() {
        Router r = new Router(List.of("eu", "us", "ap"));
        r.evacuate("ap", Map.of("eu", 1.0, "us", 1.0));
        assertThrows(IllegalArgumentException.class, () -> r.evacuate("eu", Map.of("ap", 1.0)),
                "ap is evacuated itself");
        r.evacuate("eu", Map.of("us", 1.0));
        for (int i = 0; i < 100; i++) {
            assertEquals("us", r.route("ap", i / 100.0), "nobody is left in eu");
            assertEquals("us", r.route("eu", i / 100.0));
        }
    }

    @Test
    void theRouterRefusesWeightsThatAreNotFinite() {
        Router r = new Router(List.of("eu", "us", "ap"));
        for (double bad : new double[] {Double.POSITIVE_INFINITY, Double.NaN, -1}) {
            assertThrows(IllegalArgumentException.class, () -> r.evacuate("ap", Map.of("eu", bad)), "weight " + bad);
        }
        assertThrows(IllegalArgumentException.class,
                () -> r.evacuate("ap", Map.of("eu", Double.MAX_VALUE, "us", Double.MAX_VALUE)), "an infinite sum");
        assertEquals("ap", r.route("ap", 0.5));
    }

    @Test
    void endedFaultsAreForgotten() {
        FaultSchedule f = new FaultSchedule();
        f.add(Fault.hang("eu", Dependency.ADS, 0, 1));
        f.add(Fault.hang("eu", Dependency.ADS, 0, 9));
        f.removeEnded(1_000_000);
        assertEquals(1, f.all().size());
        assertTrue(f.effect("eu", Dependency.ADS, 0, 2_000_000).hang());
    }

    @Test
    void lookingAtManyProductsStoresNothing() throws Exception {
        Backends b = new Backends(Config.defaults(), new Rand(1), new FaultSchedule(), Map.of("eu", 1_000.0));
        for (int i = 0; i < 1_000; i++) {
            b.price("made-up-" + i);
            b.stock("made-up-" + i);
            assertFalse(b.tryReserve("made-up-" + i, 1_000_000));
        }
        for (String field : List.of("prices", "stock")) {
            var f = Backends.class.getDeclaredField(field);
            f.setAccessible(true);
            assertEquals(0, ((Map<?, ?>) f.get(b)).size(), field);
        }
        int before = b.stock("sold");
        assertTrue(b.tryReserve("sold", 1));
        assertEquals(before - 1, b.stock("sold"));
    }

    @Test
    void theWritePathMonitorNeedsTwoFailuresToGoDownAndThreeSuccessesToComeBack() {
        WritePathMonitor w = new WritePathMonitor(Config.defaults());
        assertFalse(w.probe(false));
        assertTrue(w.available());
        assertTrue(w.probe(false));
        assertFalse(w.available());
        assertFalse(w.probe(true));
        assertFalse(w.probe(true));
        assertTrue(w.probe(true));
        assertTrue(w.available());
        assertEquals(2, w.changes());
    }

    @Test
    void hashingIsStableAndSpreadsSkusOverShards() {
        assertEquals(Hashing.fnv("sku-1"), Hashing.fnv("sku-1"));
        int[] counts = new int[4];
        for (int i = 0; i < 4_000; i++) {
            counts[Hashing.shard("sku-" + i, 4)]++;
        }
        for (int n : counts) {
            assertTrue(n > 850 && n < 1_150, "shard count " + n);
        }
    }

    @Test
    void zipfPutsMostRequestsOnAFewKeys() {
        Rand.Zipf z = new Rand.Zipf(20_000, 1.0);
        assertEquals(1.0, z.shareOfTop(20_000), 1e-9);
        assertTrue(z.shareOfTop(4_000) > 0.8, "20% of SKUs take over 80% of requests");
        Rand r = new Rand(1);
        int top = 0;
        for (int i = 0; i < 10_000; i++) {
            if (z.sample(r.uniform()) < 10) {
                top++;
            }
        }
        assertEquals(z.shareOfTop(10), top / 10_000.0, 0.02);
    }

    @Test
    void theFluidQueueMakesWorkWaitWhenOfferedFasterThanServed() {
        ServiceQueue q = new ServiceQueue(1_000); // 1,000 units per second
        assertEquals(1_000, q.admit(0, 1)); // 1 unit = 1 ms of service
        assertEquals(2_000, q.admit(0, 1), "the second unit waits for the first");
        assertEquals(0, q.backlogMicros(5_000));
        assertEquals(0.002, q.utilisation(0), 1e-9);
    }

    @Test
    void workBookedForLaterDoesNotHoldUpWorkThatArrivesBeforeIt() {
        ServiceQueue q = new ServiceQueue(1_000);
        assertEquals(2_000, q.admit(100_000, 2), "a fallback query booked for 100 ms from now");
        assertEquals(1_000, q.admit(0, 1), "the shard is idle until then");
        assertEquals(1_500, q.admit(98_500, 1.5), "exactly fits in front of the booking");
        assertEquals(4_000, q.admit(99_000, 1), "no gap left: served behind it");
        assertEquals(1_000, q.admit(50_000, 1), "the rest of the gap is still there");
    }

    @Test
    void configCopiesAreIndependent() {
        Config a = Config.defaults();
        Config b = a.copy();
        b.budgetMicros = 1;
        b.specs.clear();
        assertEquals(200_000, a.budgetMicros);
        assertFalse(a.specs.isEmpty());
        assertEquals(Criticality.CRITICAL, Dependency.CATALOGUE.criticality());
        assertEquals(1.0, Dependency.PAGE.stream().mapToDouble(Dependency::revenueShare).sum(), 1e-9);
    }
}
