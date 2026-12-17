package behavioral.strategy;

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
}
