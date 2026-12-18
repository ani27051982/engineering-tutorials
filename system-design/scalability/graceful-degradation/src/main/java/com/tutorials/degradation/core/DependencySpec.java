package com.tutorials.degradation.core;

/**
 * How one dependency behaves when healthy and how the page treats it.
 *
 * @param timeoutMicros    per-call timeout (the call also never outlives the page budget)
 * @param medianMicros     median latency when healthy (log-normal)
 * @param sigma            log-normal spread; 0.5 puts the p99 at about 3.2x the median
 * @param dbUnits          product-database work per call (catalogue and inventory read it)
 * @param cpuUnits         page-tier CPU spent on the call (connection, parsing, rendering the
 *                         widget); the simulation's CPU model charges it, so dropping an
 *                         optional widget frees capacity for the rest of the page
 * @param staleBoundMicros how old a cached copy may be and still be served (0: never)
 * @author Animesh Kumar Dubey
 */
public record DependencySpec(long timeoutMicros, long medianMicros, double sigma, double dbUnits,
                             double cpuUnits, long staleBoundMicros) {

    /**
     * @param factor multiply every duration by this
     * @return a copy with timeouts, latencies and bounds scaled (stale bounds are kept)
     */
    public DependencySpec scaled(double factor) {
        return new DependencySpec(Math.round(timeoutMicros * factor), Math.round(medianMicros * factor), sigma,
                dbUnits, cpuUnits, staleBoundMicros);
    }
}
