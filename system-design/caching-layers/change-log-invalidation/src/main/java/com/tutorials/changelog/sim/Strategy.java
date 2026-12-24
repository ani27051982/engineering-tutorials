package com.tutorials.changelog.sim;

/**
 * Who deletes cache keys in a simulation run.
 *
 * @author Animesh Kumar Dubey
 */
public enum Strategy {
    /** The app server, after its commit. */
    APP("app deletes", true, false, 1, 0, true),
    /** The invalidator, one packet per delete. */
    LOG_UNBATCHED("log deletes, unbatched", false, true, 1, 0, true),
    /** The invalidator, up to 50 deletes or 5 ms per packet. */
    LOG_BATCHED("log deletes, batched", false, true, 50, 5_000, true),
    /** The same, with cache nodes that ignore versions. */
    LOG_NO_VERSIONS("log batched, no versions", false, true, 50, 5_000, false),
    /** Both: the app server at once, the invalidator as the guarantee. */
    BOTH("both", true, true, 50, 5_000, true),
    /** Both, with cache nodes that ignore versions. */
    BOTH_NO_VERSIONS("both, no versions", true, true, 50, 5_000, false);

    final String label;
    final boolean appDeletes;
    final boolean logDeletes;
    final int batchSize;
    final long flushDelayMicros;
    final boolean versioned;

    Strategy(String label, boolean appDeletes, boolean logDeletes, int batchSize, long flushDelayMicros,
             boolean versioned) {
        this.label = label;
        this.appDeletes = appDeletes;
        this.logDeletes = logDeletes;
        this.batchSize = batchSize;
        this.flushDelayMicros = flushDelayMicros;
        this.versioned = versioned;
    }

    /** @return the name in tables */
    public String label() {
        return label;
    }
}
