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

    /**
     * Runnable demo of the Decorator lesson: add-ons wrap a base drink at run time, each layer
     * adding its price and name; the same drink built by hand and from menu keys; an unknown menu
     * key is rejected.
     *
     * <p>Run from {@code designpatterns/java}: {@code make run CLASS=structural.decorator.CoffeeShop}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Decorator: CoffeeShop ==");
        Beverage espresso = new Espresso();
        System.out.println("Espresso -> " + espresso.description() + ", " + espresso.costCents() + " cents");
        // Each wrapper forwards to the drink inside and adds its own part on the way out.
        Beverage withMilk = new Milk(espresso);
        System.out.println("new Milk(espresso) -> " + withMilk.description() + ", " + withMilk.costCents() + " cents");
        Beverage full = new Whip(withMilk);
        System.out.println("new Whip(new Milk(espresso)) -> " + full.description() + ", " + full.costCents() + " cents");
        Beverage ordered = order("house_blend", List.of("milk", "sugar", "whip"));
        System.out.println("order(house_blend, [milk, sugar, whip]) -> " + ordered.description() + ", "
                + ordered.costCents() + " cents");
        // Decorators can repeat: a double shot of sugar is just two wrappers.
        Beverage sweet = order("espresso", List.of("sugar", "sugar"));
        System.out.println("order(espresso, [sugar, sugar]) -> " + sweet.description() + ", " + sweet.costCents() + " cents");
        System.out.println("order(espresso, []) -> " + order("espresso", List.of()).description());
        try {
            order("espresso", List.of("caramel"));
        } catch (IllegalArgumentException e) {
            System.out.println("order(espresso, [caramel]) -> error: " + e.getMessage());
        }
    }
}
