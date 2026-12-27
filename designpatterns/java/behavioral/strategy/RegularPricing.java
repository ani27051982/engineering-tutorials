package behavioral.strategy;

/**
 * No discount: {@code unit * quantity}.
 *
 * @author Animesh Kumar Dubey
 */
public final class RegularPricing implements PricingStrategy {

    /** Creates the strategy. */
    public RegularPricing() {
        // stateless
    }

    @Override
    public long totalCents(long unitPriceCents, int quantity) {
        PricingStrategy.requireValid(unitPriceCents, quantity);
        return Math.multiplyExact(unitPriceCents, (long) quantity);
    }
}
