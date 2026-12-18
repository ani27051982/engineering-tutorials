package com.tutorials.degradation.core;

/**
 * What one circuit breaker (and one brownout controller) covers.
 *
 * @author Animesh Kumar Dubey
 */
public enum Granularity {
    /** One per dependency for the whole fleet: a broken shard in one region hides in the average. */
    GLOBAL,
    /** One per dependency and region. */
    REGION,
    /** One per dependency, region and database shard (for sharded dependencies). */
    SHARD
}
