package com.tutorials.degradation.core;

import com.tutorials.degradation.model.Dependency;
import java.util.List;
import java.util.Set;

/**
 * Brownout levels: what the page stops calling at each level to protect the rest.
 *
 * <ul>
 *   <li>0: everything.</li>
 *   <li>1: no ads, no live recommendations (static top sellers instead).</li>
 *   <li>2: also no live reviews (cached ones if fresh enough) and no personalisation.</li>
 *   <li>3: static catalogue only: no dependency is called; catalogue from the cache or the
 *       static snapshot, price from the cache, availability confirmed at checkout.</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public final class Levels {

    /** Highest level. */
    public static final int MAX = 3;

    private static final Set<Dependency> L1 = Set.of(Dependency.ADS, Dependency.RECOMMENDATIONS);
    private static final Set<Dependency> L2 = Set.of(Dependency.ADS, Dependency.RECOMMENDATIONS, Dependency.REVIEWS,
            Dependency.PERSONALISATION);

    private Levels() {
    }

    /**
     * @param level brownout level
     * @param d     dependency
     * @return true if the page does not call {@code d} at this level
     */
    public static boolean dropped(int level, Dependency d) {
        return switch (level) {
            case 0 -> false;
            case 1 -> L1.contains(d);
            case 2 -> L2.contains(d);
            default -> true;
        };
    }

    /** @return one line per level, for the API and the README */
    public static List<String> describe() {
        return List.of("0: full page", "1: drop ads and live recommendations (static top sellers)",
                "2: also drop live reviews and personalisation", "3: static catalogue only (no dependency calls)");
    }
}
