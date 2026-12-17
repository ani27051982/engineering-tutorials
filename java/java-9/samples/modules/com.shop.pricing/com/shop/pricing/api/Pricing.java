package com.shop.pricing.api;

import com.shop.pricing.internal.Rounding;
import java.util.Comparator;
import java.util.List;
import java.util.ServiceLoader;
import java.util.stream.Collectors;

/**
 * Exported entry point of the pricing module. It finds every PriceRule provider with the
 * Java 9 {@code ServiceLoader.stream()} and applies them in name order.
 *
 * @author Animesh Kumar Dubey
 */
public final class Pricing {

    private Pricing() {
    }

    /**
     * Loads all providers of PriceRule visible on the module path.
     *
     * @return the rules sorted by name
     */
    public static List<PriceRule> rules() {
        // ServiceLoader.stream() (new in Java 9) yields Provider objects; get() instantiates them.
        return ServiceLoader.load(PriceRule.class).stream()
                .map(ServiceLoader.Provider::get)
                .sorted(Comparator.comparing(PriceRule::name))
                .collect(Collectors.toList());
    }

    /**
     * Applies every rule, then rounds with the module-internal helper.
     *
     * @param cents the base price
     * @return the final price
     */
    public static long finalPrice(long cents) {
        long result = cents;
        for (PriceRule r : rules()) {
            result = r.apply(result);
        }
        return Rounding.toNearestTen(result);
    }
}
