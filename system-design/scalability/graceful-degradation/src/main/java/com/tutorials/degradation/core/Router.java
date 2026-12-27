package com.tutorials.degradation.core;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Routes each user's request to a serving region. Normally a user is served by their home
 * region; when a region is evacuated its traffic is split over the others by weight. A
 * statically stable fleet keeps enough spare capacity in every region to take its share of
 * an evacuated region without scaling up first (scaling is exactly what may be broken
 * during the event).
 *
 * @author Animesh Kumar Dubey
 */
public final class Router {

    private final List<String> regions;
    private final Map<String, Map<String, Double>> routes = new LinkedHashMap<>();

    /**
     * @param regions every region
     */
    public Router(List<String> regions) {
        this.regions = List.copyOf(regions);
        reset();
    }

    /** Every region serves its own users again. */
    public synchronized void reset() {
        routes.clear();
        for (String r : regions) {
            routes.put(r, Map.of(r, 1.0));
        }
    }

    /**
     * Moves a region's traffic to others: its own users, and the users it was serving for
     * regions evacuated earlier. A region that is itself evacuated cannot be a target.
     *
     * @param from    region to evacuate
     * @param targets serving region to weight (weights are normalised)
     */
    public synchronized void evacuate(String from, Map<String, Double> targets) {
        if (!routes.containsKey(from)) {
            throw new IllegalArgumentException("unknown region " + from);
        }
        double sum = 0;
        for (Map.Entry<String, Double> e : targets.entrySet()) {
            if (!routes.containsKey(e.getKey()) || e.getKey().equals(from)
                    || !Double.isFinite(e.getValue()) || e.getValue() < 0) {
                throw new IllegalArgumentException("bad target " + e.getKey());
            }
            if (!routes.get(e.getKey()).containsKey(e.getKey())) {
                throw new IllegalArgumentException("target " + e.getKey() + " is itself evacuated");
            }
            sum += e.getValue();
        }
        if (sum <= 0 || !Double.isFinite(sum)) {
            throw new IllegalArgumentException("weights must add up to a number above 0");
        }
        // Fixed order (the region list), whatever map the caller passed: a user's slot in
        // [0, 1) must land in the same region on every run, and Map.of has no fixed order.
        Map<String, Double> norm = new LinkedHashMap<>();
        for (String r : regions) {
            Double w = targets.get(r);
            if (w != null) {
                norm.put(r, w / sum);
            }
        }
        routes.put(from, norm);
        for (Map.Entry<String, Map<String, Double>> e : routes.entrySet()) {
            Double moved = e.getValue().get(from);
            if (moved != null) { // evacuated here earlier: its users must leave this region too
                Map<String, Double> split = new LinkedHashMap<>();
                for (String r : regions) {
                    double w = (r.equals(from) ? 0 : e.getValue().getOrDefault(r, 0.0))
                            + moved * norm.getOrDefault(r, 0.0);
                    if (w > 0) {
                        split.put(r, w);
                    }
                }
                e.setValue(split);
            }
        }
    }

    /**
     * @param home home region of the user
     * @param u    uniform in [0, 1) (a hash of the user id in production)
     * @return the serving region
     */
    public synchronized String route(String home, double u) {
        Map<String, Double> w = routes.get(home);
        if (w == null) {
            throw new IllegalArgumentException("unknown region " + home);
        }
        double acc = 0;
        String last = home;
        for (Map.Entry<String, Double> e : w.entrySet()) {
            acc += e.getValue();
            last = e.getKey();
            if (u < acc) {
                return last;
            }
        }
        return last;
    }

    /** @return the routing table */
    public synchronized Map<String, Map<String, Double>> table() {
        return new LinkedHashMap<>(routes);
    }

    /** @return the regions */
    public List<String> regions() {
        return regions;
    }
}
