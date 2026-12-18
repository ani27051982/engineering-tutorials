package com.tutorials.degradation.sim;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The traffic a simulation drives: Poisson page views per home region, SKUs drawn from a
 * Zipf distribution (a few hot products, a long tail), surges (a flash sale) and region
 * evacuations.
 *
 * @param rates            page views per second by home region
 * @param durationMicros   how long arrivals continue
 * @param skus             distinct SKUs (sku-1 is the most popular)
 * @param zipf             Zipf exponent
 * @param workerSeconds    page workers per region = rate x this x headroom (0.1: room for
 *                         an average page of 100 ms at full rate)
 * @param headroom         page-tier capacity (CPU and workers) as a multiple of what the
 *                         region's normal traffic needs at level 0 (1.6: 62% busy)
 * @param dbHeadroom       database shard throughput as a multiple of normal load
 * @param surges           traffic surges
 * @param evacuations      region evacuations
 * @author Animesh Kumar Dubey
 */
public record Workload(Map<String, Double> rates, long durationMicros, int skus, double zipf, double workerSeconds,
                       double headroom, double dbHeadroom, List<Surge> surges, List<Evacuation> evacuations) {

    /**
     * A traffic multiplier for one region during a window.
     *
     * @param region     home region
     * @param fromMicros start
     * @param toMicros   end
     * @param multiplier rate multiplier (2.0: twice the traffic)
     */
    public record Surge(String region, long fromMicros, long toMicros, double multiplier) {
    }

    /**
     * Moves a region's users to other regions from a given time on.
     *
     * @param region  region to evacuate
     * @param atMicros when
     * @param targets serving region to weight
     */
    public record Evacuation(String region, long atMicros, Map<String, Double> targets) {
    }

    /**
     * @return three regions (eu 400/s, us 600/s, ap 200/s), 60 s, 20,000 SKUs, Zipf 1.0,
     *         page tier at 1.6x and database at 2.5x normal load
     */
    public static Workload standard() {
        Map<String, Double> rates = new LinkedHashMap<>();
        rates.put("eu", 400.0);
        rates.put("us", 600.0);
        rates.put("ap", 200.0);
        return new Workload(rates, 60_000_000L, 20_000, 1.0, 0.1, 1.6, 2.5, List.of(), List.of());
    }

    /**
     * @param region home region
     * @param now    time
     * @return arrivals per second at that time
     */
    public double rate(String region, long now) {
        double r = rates.get(region);
        for (Surge s : surges) {
            if (s.region().equals(region) && now >= s.fromMicros() && now < s.toMicros()) {
                r *= s.multiplier();
            }
        }
        return r;
    }

    /**
     * @param region serving region
     * @return page workers in that region
     */
    public int workers(String region) {
        return (int) Math.ceil(rates.get(region) * workerSeconds * headroom);
    }

    /**
     * @param s surges
     * @return a copy with these surges
     */
    public Workload withSurges(List<Surge> s) {
        return new Workload(rates, durationMicros, skus, zipf, workerSeconds, headroom, dbHeadroom, s, evacuations);
    }

    /**
     * @param e evacuations
     * @return a copy with these evacuations
     */
    public Workload withEvacuations(List<Evacuation> e) {
        return new Workload(rates, durationMicros, skus, zipf, workerSeconds, headroom, dbHeadroom, surges, e);
    }

    /**
     * @param h worker headroom
     * @return a copy with this headroom
     */
    public Workload withHeadroom(double h) {
        return new Workload(rates, durationMicros, skus, zipf, workerSeconds, h, dbHeadroom, surges, evacuations);
    }

    /**
     * @param r        page views per second by region
     * @param duration seconds
     * @return a copy with these rates and duration
     */
    public Workload with(Map<String, Double> r, double duration) {
        return new Workload(r, Math.round(duration * 1e6), skus, zipf, workerSeconds, headroom, dbHeadroom, surges,
                evacuations);
    }
}
