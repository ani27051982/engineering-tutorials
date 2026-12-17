package behavioral.strategy;

import java.util.Map;

/**
 * The context of the Strategy pattern: it holds a strategy and delegates the varying part (how to
 * price) to it. Swapping the strategy changes behaviour without touching this class or adding an
 * {@code if/else} per promotion.
 *
 * @author Animesh Kumar Dubey
 */
public final class Checkout {

    private PricingStrategy strategy;

    /**
     * Creates a checkout with an initial strategy.
     *
     * @param strategy pricing strategy, not null
     */
    public Checkout(PricingStrategy strategy) {
        setStrategy(strategy);
    }

    /**
     * Swaps the strategy at run time (for example when a promotion starts).
     *
     * @param strategy new strategy, not null
     * @throws IllegalArgumentException if the strategy is null
     */
    public void setStrategy(PricingStrategy strategy) {
        if (strategy == null) {
            throw new IllegalArgumentException("strategy must not be null");
        }
        this.strategy = strategy;
    }

    /**
     * Prices one order line with the current strategy.
     *
     * @param unitPriceCents unit price in cents
     * @param quantity number of units
     * @return total in cents
     */
    public long total(long unitPriceCents, int quantity) {
        return strategy.totalCents(unitPriceCents, quantity);
    }

    /**
     * Runnable demo of the Strategy lesson: one {@code Checkout} prices the same cart with the
     * regular, percentage and bulk strategies, swapped at run time, then builds a strategy from a
     * name and parameters (as a config file would). Invalid inputs are rejected.
     *
     * <p>Run from {@code designpatterns/java}: {@code make run CLASS=behavioral.strategy.Checkout}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Strategy: Checkout ==");
        Checkout checkout = new Checkout(new RegularPricing());
        System.out.println("regular, 3 x 1999 -> " + checkout.total(1999, 3) + " cents");
        // The context never changes; only the algorithm object plugged into it does.
        checkout.setStrategy(new PercentageDiscount(10));
        System.out.println("setStrategy(10% off), 3 x 1999 -> " + checkout.total(1999, 3) + " cents");
        checkout.setStrategy(new BulkDiscount(5, 100));
        System.out.println("setStrategy(bulk: 100 off each from 5), 4 x 1000 -> " + checkout.total(1000, 4)
                + ", 5 x 1000 -> " + checkout.total(1000, 5) + " cents");
        PricingStrategy fromConfig = PricingStrategies.fromName("bulk", Map.of("threshold", 2, "discount_cents", 50));
        checkout.setStrategy(fromConfig);
        System.out.println("fromName(bulk {threshold 2, discount_cents 50}), 3 x 500 -> " + checkout.total(500, 3) + " cents");
        System.out.println("zero quantity -> " + checkout.total(1999, 0) + " cents");
        try {
            new PercentageDiscount(150);
        } catch (IllegalArgumentException e) {
            System.out.println("new PercentageDiscount(150) -> error: " + e.getMessage());
        }
        try {
            PricingStrategies.fromName("coupon", Map.of());
        } catch (IllegalArgumentException e) {
            System.out.println("fromName(\"coupon\") -> error: " + e.getMessage());
        }
    }
}
