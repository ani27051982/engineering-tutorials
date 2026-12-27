package com.tutorials.degradation.model;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A rendered (or failed) product page.
 *
 * @param sku            the product
 * @param region         the region that served it
 * @param shard          the product-database shard of the SKU
 * @param level          brownout level in force when it was rendered (0 to 3)
 * @param status         full, degraded or failed
 * @param failure        why it failed ({@code catalogue_missing}, or over its budget: {@code shed},
 *                       {@code queue_timeout}, {@code client_timeout}); null otherwise
 * @param readOnly       true when the write path is down (no add to cart, no checkout)
 * @param buyable        true when the buy box is shown (price known and the site writable)
 * @param components     one component per page dependency, in {@link Dependency#PAGE} order
 * @param latencyMicros  time from arrival to response
 * @param revenueFraction share of the page's expected revenue kept (0 to 1)
 * @author Animesh Kumar Dubey
 */
public record Page(String sku, String region, int shard, int level, PageStatus status, String failure,
                   boolean readOnly, boolean buyable, Map<Dependency, Component> components, long latencyMicros,
                   double revenueFraction) {

    /** @return the components that are not live, as {@code X-Degraded} parts */
    public List<String> degradedParts() {
        List<String> out = new ArrayList<>();
        for (Component c : components.values()) {
            if (c.source() != Source.LIVE) {
                out.add(c.headerPart());
            }
        }
        if (readOnly) {
            out.add("cart=read-only");
        }
        return out;
    }

    /** @return the oldest stale value served, in whole seconds (0 when nothing is stale) */
    public long maxStaleSeconds() {
        long max = 0;
        for (Component c : components.values()) {
            if (c.source() == Source.STALE) {
                max = Math.max(max, c.ageMicros() / 1_000_000);
            }
        }
        return max;
    }

    /** @return the page as a JSON-ready map */
    public Map<String, Object> toMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("sku", sku);
        m.put("region", region);
        m.put("status", status.name());
        if (failure != null) {
            m.put("failure", failure);
        }
        m.put("brownoutLevel", level);
        m.put("readOnly", readOnly);
        m.put("buyable", buyable);
        m.put("latencyMs", Math.round(latencyMicros / 100.0) / 10.0);
        m.put("revenueFraction", Math.round(revenueFraction * 1000.0) / 1000.0);
        Map<String, Object> comps = new LinkedHashMap<>();
        for (Component c : components.values()) {
            Map<String, Object> v = new LinkedHashMap<>();
            v.put("source", c.source().label());
            if (c.reason() != null) {
                v.put("reason", c.reason());
            }
            if (c.source() == Source.STALE || c.ageMicros() > 0) {
                v.put("ageSeconds", c.ageMicros() / 1_000_000);
            }
            if (c.value() != null) {
                v.put("value", c.value());
            }
            comps.put(c.dependency().label(), v);
        }
        m.put("components", comps);
        m.put("degraded", degradedParts());
        return m;
    }
}
