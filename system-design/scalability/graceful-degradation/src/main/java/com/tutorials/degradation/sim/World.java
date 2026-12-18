package com.tutorials.degradation.sim;

import com.tutorials.degradation.backend.Backends;
import com.tutorials.degradation.backend.Fault;
import com.tutorials.degradation.backend.FaultSchedule;
import com.tutorials.degradation.core.Config;
import com.tutorials.degradation.core.FeatureFlags;
import com.tutorials.degradation.core.Rand;
import com.tutorials.degradation.engine.CallRunner;
import com.tutorials.degradation.engine.CheckoutService;
import com.tutorials.degradation.engine.PageRequest;
import com.tutorials.degradation.engine.PageService;
import com.tutorials.degradation.engine.VirtualCalls;
import com.tutorials.degradation.model.Page;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A small world on the virtual clock for worked examples and unit tests: one page service
 * with its fake dependencies, rendering one page at a time at chosen moments. Ticks
 * (brownout windows, write-path probes) run every second as time advances.
 *
 * @author Animesh Kumar Dubey
 */
public final class World {

    private final Config cfg;
    private final EventLoop loop = new EventLoop();
    private final Backends backends;
    private final PageService pages;
    private final CheckoutService checkout;
    private final VirtualCalls runner;
    private final FaultSchedule faults = new FaultSchedule();
    private final FeatureFlags flags = new FeatureFlags();
    private final List<CallRunner.Outcome> lastCalls = new ArrayList<>();
    private long lastTick;
    private long ids;

    /**
     * @param cfg     settings
     * @param regions regions
     */
    public World(Config cfg, List<String> regions) {
        this.cfg = cfg;
        Map<String, Double> db = new LinkedHashMap<>();
        for (String r : regions) {
            db.put(r, 10_000.0);
        }
        this.backends = new Backends(cfg, new Rand(cfg.seed), faults, db);
        this.pages = new PageService(cfg, regions, backends, flags, null);
        this.checkout = new CheckoutService(cfg, pages);
        this.runner = new VirtualCalls(backends, cfg);
        pages.observeCalls((req, shard, o, start) -> lastCalls.add(o));
    }

    /**
     * @param cfg settings
     * @return a world with one region, {@code eu}
     */
    public static World eu(Config cfg) {
        return new World(cfg, List.of("eu"));
    }

    /**
     * Moves the clock, running ticks on every whole tick boundary on the way.
     *
     * @param micros target time
     */
    public void advanceTo(long micros) {
        while (lastTick + cfg.tickMicros <= micros) {
            lastTick += cfg.tickMicros;
            loop.runUntil(lastTick);
            pages.tick(lastTick);
        }
        loop.runUntil(micros);
    }

    /**
     * Renders one page that arrived now.
     *
     * @param region  serving region
     * @param sku     product
     * @param seconds time
     * @return the page
     */
    public Page render(String region, String sku, double seconds) {
        return render(region, sku, Math.round(seconds * 1e6), 0);
    }

    /**
     * Renders one page.
     *
     * @param region       serving region
     * @param sku          product
     * @param startMicros  when a worker picks it up
     * @param queuedMicros how long it waited before that (part of its budget is gone)
     * @return the page
     */
    public Page render(String region, String sku, long startMicros, long queuedMicros) {
        advanceTo(startMicros);
        lastCalls.clear();
        PageRequest req = new PageRequest("w-" + (++ids), region, sku, "u-7");
        Page p = pages.render(req, startMicros - queuedMicros, startMicros, runner, loop::at);
        loop.runUntil(startMicros - queuedMicros + p.latencyMicros());
        pages.pageDone(p);
        return p;
    }

    /** @return the calls the last render made, in order */
    public List<CallRunner.Outcome> lastCalls() {
        return new ArrayList<>(lastCalls);
    }

    /**
     * @param f a fault to add
     */
    public void fault(Fault f) {
        faults.add(f);
    }

    /** @return current virtual time */
    public long now() {
        return loop.now();
    }

    /** @return the page service */
    public PageService pages() {
        return pages;
    }

    /** @return checkout */
    public CheckoutService checkout() {
        return checkout;
    }

    /** @return fake dependencies */
    public Backends backends() {
        return backends;
    }

    /** @return kill switches */
    public FeatureFlags flags() {
        return flags;
    }

    /** @return settings */
    public Config config() {
        return cfg;
    }
}
