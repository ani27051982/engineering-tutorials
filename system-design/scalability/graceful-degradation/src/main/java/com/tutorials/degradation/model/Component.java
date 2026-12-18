package com.tutorials.degradation.model;

/**
 * One part of a product page.
 *
 * @param dependency the dependency it comes from
 * @param source     live, stale, approximate, static, hidden or missing
 * @param reason     why it is not live ({@code timeout}, {@code error}, {@code breaker_open},
 *                   {@code level_2}, {@code kill_switch}, {@code no_budget}, ...); null when live
 * @param value      what the page shows (a map, list or string); null when hidden or missing
 * @param ageMicros  age of a stale or approximate value; 0 when live
 * @author Animesh Kumar Dubey
 */
public record Component(Dependency dependency, Source source, String reason, Object value, long ageMicros) {

    /**
     * @param dependency the dependency
     * @param value      the live value
     * @return a live component
     */
    public static Component live(Dependency dependency, Object value) {
        return new Component(dependency, Source.LIVE, null, value, 0);
    }

    /** @return a short description for the {@code X-Degraded} header, e.g. {@code price=stale-42s} */
    public String headerPart() {
        String s = dependency.label() + "=" + source.label();
        if (source == Source.STALE || (source == Source.APPROXIMATE && ageMicros > 0)) {
            s += "-" + (ageMicros / 1_000_000) + "s";
        }
        return s;
    }
}
