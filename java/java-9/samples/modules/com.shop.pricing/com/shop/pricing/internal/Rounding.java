package com.shop.pricing.internal;

/**
 * Public class in a NON-exported package: usable inside com.shop.pricing only. Another module
 * that imports it fails to compile with "package com.shop.pricing.internal is not visible".
 *
 * @author Animesh Kumar Dubey
 */
public final class Rounding {

    private Rounding() {
    }

    /**
     * Rounds to the nearest multiple of ten cents.
     *
     * @param cents the price
     * @return the rounded price
     */
    public static long toNearestTen(long cents) {
        return Math.round(cents / 10.0) * 10;
    }
}
