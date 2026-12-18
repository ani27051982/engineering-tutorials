package com.tutorials.degradation.core;

/**
 * How the page replaces recommendations it could not get.
 *
 * @author Animesh Kumar Dubey
 */
public enum RecsFallback {
    /** A top-sellers list computed offline and held in memory: costs nothing at request time. */
    STATIC_TOP_SELLERS,
    /**
     * The tempting one: compute top sellers with an aggregate query on the product database,
     * which is the same database the catalogue and inventory read. It turns a recommendations
     * outage into a database overload and a full outage (see the expensive fallback example).
     */
    DB_TOP_SELLERS
}
