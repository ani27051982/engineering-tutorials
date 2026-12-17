package com.shop.hacker;

import com.shop.pricing.internal.Rounding; // not exported: compile error on purpose

/**
 * Tries to use a public class from a non-exported package; strong encapsulation forbids it.
 *
 * @author Animesh Kumar Dubey
 */
public final class Hack {

    private Hack() {
    }

    /**
     * Would call the internal helper if the module system allowed it.
     *
     * @return never compiles
     */
    public static long use() {
        return Rounding.toNearestTen(5);
    }
}
