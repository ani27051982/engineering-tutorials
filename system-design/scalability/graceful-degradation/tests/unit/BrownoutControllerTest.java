package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tutorials.degradation.core.BrownoutController;
import com.tutorials.degradation.core.Config;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The brownout controller: fast up, slow down, a settle window after each change, a dwell
 * that doubles after a flap, a load check before stepping down, and manual pins.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class BrownoutControllerTest {

    private static final long S = 1_000_000L;

    /** Feeds one window: 100 pages, some failed, all at the given latency. */
    private static int window(BrownoutController c, long atSeconds, int failed, long latencyMs) {
        for (int i = 0; i < 100; i++) {
            c.observe(latencyMs * 1_000, i < failed);
        }
        return c.tick(atSeconds * S);
    }

    @Test
    void stepsUpOnOneBadWindowAndIgnoresTheWindowThatStraddlesTheChange() {
        BrownoutController c = new BrownoutController("eu", Config.defaults());
        assertEquals(0, window(c, 1, 0, 30));
        assertEquals(1, window(c, 2, 5, 30), "5% errors is above the 2% trigger");
        assertEquals(1, window(c, 3, 5, 30), "this window mixed both levels: no judgement");
        assertEquals(2, window(c, 4, 5, 30));
    }

    @Test
    void ignoresTheStraddlingWindowAlsoWhenTicksComeLate() {
        BrownoutController c = new BrownoutController("eu", Config.defaults());
        int[] expected = {1, 1, 2, 2, 3};
        for (int i = 0; i < expected.length; i++) {
            for (int p = 0; p < 100; p++) {
                c.observe(30_000, p < 5);
            }
            // on a real clock two ticks are never exactly one second apart: here each is 50 us late
            assertEquals(expected[i], c.tick((i + 1) * (S + 50)), "window " + i);
        }
    }

    @Test
    void aPinIsRecordedAtTheTimeItWasMade() {
        BrownoutController c = new BrownoutController("eu", Config.defaults());
        c.override(2, 7 * S);
        assertEquals(7 * S, c.history().get(0).atMicros());
        c.override(1, 9 * S);
        assertEquals(9 * S, c.history().get(1).atMicros());
    }

    @Test
    void aSlowP95AloneAlsoStepsUp() {
        Config cfg = Config.defaults();
        BrownoutController c = new BrownoutController("eu", cfg);
        assertEquals(1, window(c, 1, 0, (long) (cfg.upP95Fraction * cfg.budgetMicros / 1000) + 5));
    }

    @Test
    void stepsDownOnlyAfterFiveGoodWindowsAndTheDwell() {
        BrownoutController c = new BrownoutController("eu", Config.defaults());
        window(c, 1, 5, 30); // up to 1 at t=1
        int level = 1;
        int t = 2;
        while (level == 1 && t < 20) {
            level = window(c, t++, 0, 30);
        }
        // t=2 settles, t=3..7 are five good windows, and the 5 s dwell since t=1 has passed
        assertEquals(0, level);
        assertEquals(8, t);
        assertEquals(2, c.changes());
    }

    @Test
    void aFlapDoublesTheDwell() {
        Config cfg = Config.defaults();
        BrownoutController c = new BrownoutController("eu", cfg);
        window(c, 1, 5, 30);
        for (int t = 2; t <= 7; t++) {
            window(c, t, 0, 30);
        }
        assertEquals(0, c.level());
        window(c, 8, 0, 30); // settle
        window(c, 9, 5, 30); // up again within 30 s of the step down: a flap
        assertEquals(1, c.level());
        assertEquals(2 * cfg.baseDwellMicros, c.dwellMicros());
    }

    @Test
    void doesNotStepDownWhenTheLowerLevelWouldNotFit() {
        Config cfg = Config.defaults();
        BrownoutController c = new BrownoutController("us", cfg);
        double[] load = {1.25};
        c.loadModel((lvl, pages) -> lvl == 0 ? load[0] : 0.7);
        window(c, 1, 5, 30);
        for (int t = 2; t <= 20; t++) {
            assertEquals(1, window(c, t, 0, 30), "level 0 would be at 125% of capacity");
        }
        load[0] = 0.6;
        int t = 21;
        while (c.level() == 1 && t < 40) {
            window(c, t++, 0, 30);
        }
        assertEquals(0, c.level());
    }

    @Test
    void theNaiveControllerMovesEveryWindow() {
        Config cfg = Config.defaults();
        cfg.hysteresis = false;
        BrownoutController c = new BrownoutController("eu", cfg);
        assertEquals(1, window(c, 1, 5, 30));
        assertEquals(0, window(c, 2, 0, 30));
        assertEquals(1, window(c, 3, 5, 30));
        assertEquals(0, window(c, 4, 0, 30));
        assertEquals(4, c.changes());
    }

    @Test
    void aManualPinHoldsUntilAutoIsRestored() {
        BrownoutController c = new BrownoutController("eu", Config.defaults());
        c.override(3, 0);
        assertEquals(3, window(c, 1, 0, 10));
        assertEquals(3, window(c, 2, 0, 10));
        c.override(null, 3 * S);
        assertEquals(null, c.overridden());
        assertThrows(IllegalArgumentException.class, () -> c.override(4, 3 * S));
    }
}
