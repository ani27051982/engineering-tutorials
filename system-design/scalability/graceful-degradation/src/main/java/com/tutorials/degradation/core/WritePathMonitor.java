package com.tutorials.degradation.core;

/**
 * Health of one region's write path (cart and checkout), from periodic probes with
 * hysteresis: down after {@code downProbes} failures in a row, up again only after
 * {@code upProbes} successes in a row, so one lucky probe does not flip the site back to
 * writable in the middle of an outage. While it is down the region serves pages read-only.
 *
 * @author Animesh Kumar Dubey
 */
public final class WritePathMonitor {

    private final int downProbes;
    private final int upProbes;
    private boolean available = true;
    private int failures;
    private int successes;
    private long changes;

    /**
     * @param cfg settings
     */
    public WritePathMonitor(Config cfg) {
        this.downProbes = cfg.writeDownProbes;
        this.upProbes = cfg.writeUpProbes;
    }

    /**
     * @param healthy outcome of one probe
     * @return true if availability changed
     */
    public synchronized boolean probe(boolean healthy) {
        if (healthy) {
            failures = 0;
            if (!available && ++successes >= upProbes) {
                available = true;
                changes++;
                return true;
            }
        } else {
            successes = 0;
            if (available && ++failures >= downProbes) {
                available = false;
                changes++;
                return true;
            }
        }
        return false;
    }

    /** @return true while the write path counts as up */
    public synchronized boolean available() {
        return available;
    }

    /** @return how many times it changed */
    public synchronized long changes() {
        return changes;
    }
}
