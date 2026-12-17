package structural.decorator;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Builds decorated beverages from menu keys such as {@code "espresso"} and {@code "milk"}, the
 * same keys the shared {@code decorator.json} fixture uses.
 *
 * @author Animesh Kumar Dubey
 */
public final class CoffeeShop {

    private static final Map<String, Supplier<Beverage>> BASES = Map.of(
            "espresso", Espresso::new,
            "house_blend", HouseBlend::new);

    private static final Map<String, Function<Beverage, Beverage>> ADDONS = Map.of(
            "milk", Milk::new,
            "sugar", Sugar::new,
            "whip", Whip::new);

    private CoffeeShop() {
    }

    /**
     * Wraps the base in one decorator per add-on, in list order.
     *
     * @param base base key: {@code espresso} or {@code house_blend}
     * @param addons add-on keys: {@code milk}, {@code sugar}, {@code whip}; repeats allowed
     * @return the decorated beverage
     * @throws IllegalArgumentException for an unknown key
     */
    public static Beverage order(String base, List<String> addons) {
        Supplier<Beverage> baseMaker = BASES.get(base);
        if (baseMaker == null) {
            throw new IllegalArgumentException("unknown base: " + base);
        }
        Beverage drink = baseMaker.get();
        for (String key : addons) {
            Function<Beverage, Beverage> wrap = ADDONS.get(key);
            if (wrap == null) {
                throw new IllegalArgumentException("unknown add-on: " + key);
            }
            drink = wrap.apply(drink);
        }
        return drink;
    }
}
