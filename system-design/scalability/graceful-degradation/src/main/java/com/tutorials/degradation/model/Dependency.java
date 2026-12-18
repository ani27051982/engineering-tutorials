package com.tutorials.degradation.model;

import java.util.List;
import java.util.Locale;

/**
 * The services a product page depends on, with how critical each one is, whether its data
 * is split across product-database shards, the share of the page's expected revenue that
 * rides on it, and the fallback the page uses when it does not answer in time.
 *
 * <p>Revenue shares add up to 1.0 over the page dependencies. The buy box (price plus
 * inventory) carries 70%: a page that cannot sell has lost most of its value even if it
 * looks fine. Catalogue carries 0 because without it there is no page at all.
 *
 * @author Animesh Kumar Dubey
 */
public enum Dependency {
    /** Title, description, images. Reads the product database. */
    CATALOGUE(Criticality.CRITICAL, true, 0.00, "stale cache (1 h), then the static snapshot (24 h), else the page fails"),
    /** The price in the buy box. */
    PRICE(Criticality.PURCHASE, false, 0.40, "stale cache (10 min), marked stale and re-validated at checkout; else no buy box"),
    /** Stock level. Reads the product database. */
    INVENTORY(Criticality.PURCHASE, true, 0.30,
            "approximate: cached count (2 min), \"in stock\" only at or above a safe threshold; re-checked at checkout"),
    /** Star rating and review count. */
    REVIEWS(Criticality.OPTIONAL, false, 0.05, "stale cache (1 h), else hide the widget"),
    /** "Customers also bought". */
    RECOMMENDATIONS(Criticality.OPTIONAL, false, 0.12, "static default: the region's precomputed top sellers"),
    /** Personal greeting, sort order, segment. */
    PERSONALISATION(Criticality.OPTIONAL, false, 0.05, "static default: the generic, non-personal page"),
    /** Sponsored products. */
    ADS(Criticality.OPTIONAL, false, 0.05, "hide the widget"),
    /** Delivery estimate. */
    SHIPPING(Criticality.OPTIONAL, false, 0.03, "static default: a conservative \"ships in 3 to 5 days\""),
    /** Cart and checkout (not called to render a page; probed for read-only mode). */
    CART(Criticality.WRITE, false, 0.00, "read-only mode: browse, no add to cart, no checkout");

    /** The dependencies a page render calls, in a fixed order. */
    public static final List<Dependency> PAGE = List.of(CATALOGUE, PRICE, INVENTORY, REVIEWS, RECOMMENDATIONS,
            PERSONALISATION, ADS, SHIPPING);

    private final Criticality criticality;
    private final boolean sharded;
    private final double revenueShare;
    private final String fallback;

    Dependency(Criticality criticality, boolean sharded, double revenueShare, String fallback) {
        this.criticality = criticality;
        this.sharded = sharded;
        this.revenueShare = revenueShare;
        this.fallback = fallback;
    }

    /** @return how critical the dependency is */
    public Criticality criticality() {
        return criticality;
    }

    /** @return true when its data lives on a product-database shard chosen by SKU */
    public boolean sharded() {
        return sharded;
    }

    /** @return the share of a page's expected revenue that depends on it */
    public double revenueShare() {
        return revenueShare;
    }

    /** @return the fallback, in words */
    public String fallback() {
        return fallback;
    }

    /** @return the lower-case name used in JSON, headers and metric labels */
    public String label() {
        return name().toLowerCase(Locale.ROOT);
    }

    /**
     * @param label for example {@code "recommendations"}
     * @return the dependency
     * @throws IllegalArgumentException for an unknown name
     */
    public static Dependency of(String label) {
        try {
            return valueOf(label.trim().toUpperCase(Locale.ROOT));
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("unknown dependency " + label);
        }
    }
}
