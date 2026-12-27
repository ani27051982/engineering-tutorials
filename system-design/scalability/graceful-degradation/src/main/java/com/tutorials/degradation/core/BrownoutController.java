package com.tutorials.degradation.core;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Chooses the brownout level of one region (or of the whole fleet) from what the pages
 * themselves report: the share that failed and the p95 latency in each window (one second).
 *
 * <p>With hysteresis (the default) it steps up fast and down slowly:
 * <ul>
 *   <li>up one level after {@code upWindows} bad windows in a row (error rate above
 *       {@code upErrorRate} or p95 above {@code upP95Fraction} of the budget);</li>
 *   <li>down one level only after {@code downWindows} good windows in a row (error rate below
 *       a much lower threshold and p95 below {@code downP95Fraction} of the budget) and at
 *       least a dwell time after the last change;</li>
 *   <li>a step up soon after a step down is a flap: the dwell doubles (up to a cap), so a
 *       level that keeps proving necessary is held for longer each time. It halves again
 *       after a quiet period.</li>
 * </ul>
 * Without hysteresis (the naive controller) one bad window steps up and one window that is
 * not bad steps down. The lower level brings the load straight back, so it flaps every few
 * seconds, and every flap sends a burst of slow or failed pages.
 *
 * <p>An operator can pin a level ({@link #override}); the automatic choice resumes when
 * the override is cleared. Thread-safe.
 *
 * @author Animesh Kumar Dubey
 */
public final class BrownoutController {

    /**
     * One level change.
     *
     * @param atMicros  when
     * @param from      old level
     * @param to        new level
     * @param pages     pages in the window that triggered it
     * @param errorRate failed share in that window
     * @param p95Micros p95 latency in that window
     * @param reason    {@code bad}, {@code good}, {@code override} or {@code auto}
     * @param dwellMicros dwell in force after the change
     */
    public record Change(long atMicros, int from, int to, long pages, double errorRate, long p95Micros,
                         String reason, long dwellMicros) {
    }

    /**
     * The last closed window.
     *
     * @param pages     pages completed in it
     * @param errorRate failed share
     * @param p95Micros p95 latency
     */
    public record Window(long pages, double errorRate, long p95Micros) {
    }

    private final String name;
    private final Config cfg;
    private int level;
    private Integer override;
    private int badStreak;
    private int goodStreak;
    private long lastChange = Long.MIN_VALUE / 2;
    private boolean changedInWindow;
    private long lastDown = Long.MIN_VALUE / 2;
    private long lastHalved = Long.MIN_VALUE / 2;
    private long dwell;
    private long changes;
    private int maxLevel;
    private long pages;
    private long failures;
    private long[] samples = new long[256];
    private Window last = new Window(0, 0, 0);
    private final List<Change> history = new ArrayList<>();
    private final List<Integer> timeline = new ArrayList<>();
    private final List<Window> windows = new ArrayList<>();
    private LoadModel load = (lvl, pagesInWindow) -> Double.NaN;

    /** Predicts the page tier's load at a level, so a step down is taken only if it would fit. */
    @FunctionalInterface
    public interface LoadModel {
        /**
         * @param level         brownout level
         * @param pagesInWindow pages seen in the last window
         * @return predicted load as a fraction of capacity, or NaN if unknown
         */
        double projected(int level, long pagesInWindow);
    }

    /**
     * @param name region name, or {@code global}
     * @param cfg  thresholds
     */
    public BrownoutController(String name, Config cfg) {
        this.name = name;
        this.cfg = cfg;
        this.dwell = cfg.baseDwellMicros;
    }

    /**
     * @param model predicts the load at a level (the simulation models CPU; the real server does not)
     */
    public synchronized void loadModel(LoadModel model) {
        this.load = model;
    }

    /**
     * Records one finished page.
     *
     * @param latencyMicros its latency
     * @param failed        true if it was not served
     */
    public synchronized void observe(long latencyMicros, boolean failed) {
        if (pages == samples.length) {
            samples = Arrays.copyOf(samples, samples.length * 2);
        }
        samples[(int) pages++] = latencyMicros;
        if (failed) {
            failures++;
        }
    }

    /**
     * Closes the current window and decides the level for the next one.
     *
     * @param nowMicros current time
     * @return the level now in force
     */
    public synchronized int tick(long nowMicros) {
        long p95 = 0;
        if (pages > 0) {
            long[] s = Arrays.copyOf(samples, (int) pages);
            Arrays.sort(s);
            p95 = s[Math.max(0, (int) Math.ceil(0.95 * s.length) - 1)];
        }
        Window w = new Window(pages, pages == 0 ? 0 : (double) failures / pages, p95);
        last = w;
        pages = 0;
        failures = 0;
        // A window during which the level changed measured neither level. This is a flag, not a
        // comparison of times: real ticks are a few microseconds more or less than a tick apart.
        boolean straddles = changedInWindow;
        changedInWindow = false;
        if (windows.size() < 3_600) {
            windows.add(w);
        }
        if (override != null) {
            set(override, nowMicros, w, "override");
        } else if (w.pages() > 0) {
            decide(nowMicros, w, straddles);
        }
        if (timeline.size() < 3_600) {
            timeline.add(level);
        }
        return level;
    }

    private void decide(long now, Window w, boolean straddles) {
        long budget = cfg.budgetMicros;
        boolean bad = w.errorRate() > cfg.upErrorRate || w.p95Micros() > cfg.upP95Fraction * budget;
        if (!cfg.hysteresis) {
            if (bad && level < Levels.MAX) {
                set(level + 1, now, w, "bad");
            } else if (!bad && level > 0) {
                set(level - 1, now, w, "good");
            }
            return;
        }
        if (straddles) { // let the new level settle
            badStreak = 0;
            goodStreak = 0;
            return;
        }
        boolean good = w.errorRate() < cfg.downErrorRate && w.p95Micros() < cfg.downP95Fraction * budget;
        if (good && level > 0) {
            double projected = load.projected(level - 1, w.pages());
            good = Double.isNaN(projected) || projected < cfg.downLoadFraction;
        }
        badStreak = bad ? badStreak + 1 : 0;
        goodStreak = good ? goodStreak + 1 : 0;
        if (now - Math.max(lastChange, lastHalved) > 2 * cfg.flapWindowMicros && dwell > cfg.baseDwellMicros) {
            dwell = Math.max(cfg.baseDwellMicros, dwell / 2);
            lastHalved = now;
        }
        if (badStreak >= cfg.upWindows && level < Levels.MAX) {
            if (now - lastDown <= cfg.flapWindowMicros) {
                dwell = Math.min(cfg.maxDwellMicros, dwell * 2);
            }
            set(level + 1, now, w, "bad");
            badStreak = 0;
        } else if (goodStreak >= cfg.downWindows && level > 0 && now - lastChange >= dwell) {
            set(level - 1, now, w, "good");
            lastDown = now;
            goodStreak = 0;
        }
    }

    private void set(int to, long now, Window w, String reason) {
        if (to == level) {
            return;
        }
        history.add(new Change(now, level, to, w.pages(), w.errorRate(), w.p95Micros(), reason, dwell));
        if (history.size() > 500) {
            history.remove(0);
        }
        level = to;
        lastChange = now;
        changedInWindow = true;
        changes++;
        maxLevel = Math.max(maxLevel, level);
    }

    /**
     * Pins the level, or resumes automatic control.
     *
     * @param level     a level 0 to 3, or null for automatic
     * @param nowMicros current time (when a pin changes the level)
     */
    public synchronized void override(Integer level, long nowMicros) {
        if (level != null && (level < 0 || level > Levels.MAX)) {
            throw new IllegalArgumentException("level must be 0 to " + Levels.MAX);
        }
        this.override = level;
        if (level != null) {
            set(level, nowMicros, last, "override");
        }
    }

    /** @return the level in force */
    public synchronized int level() {
        return level;
    }

    /** @return the pinned level, or null when automatic */
    public synchronized Integer overridden() {
        return override;
    }

    /** @return region name or {@code global} */
    public String name() {
        return name;
    }

    /** @return level changes so far */
    public synchronized long changes() {
        return changes;
    }

    /** @return highest level reached */
    public synchronized int maxLevel() {
        return maxLevel;
    }

    /** @return the current dwell */
    public synchronized long dwellMicros() {
        return dwell;
    }

    /** @return the last closed window */
    public synchronized Window lastWindow() {
        return last;
    }

    /** @return level changes, oldest first (the latest 500) */
    public synchronized List<Change> history() {
        return new ArrayList<>(history);
    }

    /** @return level after each tick (first hour) */
    public synchronized List<Integer> timeline() {
        return new ArrayList<>(timeline);
    }

    /** @return every closed window (first hour) */
    public synchronized List<Window> windows() {
        return new ArrayList<>(windows);
    }
}
