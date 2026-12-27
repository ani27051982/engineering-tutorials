package behavioral.strategy;

/**
 * The strategy interface: one way of turning a unit price and a quantity into a total.
 * All money is in integer cents; floating point would turn 0.1 + 0.2 into 0.30000000000000004.
 *
 * @author Animesh Kumar Dubey
 */
@FunctionalInterface
public interface PricingStrategy {

    /**
     * Computes the total price.
     *
     * @param unitPriceCents price of one unit in cents, not negative
     * @param quantity number of units, not negative
     * @return total in cents
     * @throws ArithmeticException if the total does not fit in a {@code long}; a plain {@code *}
     *     would wrap around to a wrong, possibly negative price
     */
    long totalCents(long unitPriceCents, int quantity);

    /**
     * Shared argument check for implementations.
     *
     * @param unitPriceCents price to check
     * @param quantity quantity to check
     * @throws IllegalArgumentException if either is negative
     */
    static void requireValid(long unitPriceCents, int quantity) {
        if (unitPriceCents < 0 || quantity < 0) {
            throw new IllegalArgumentException("price and quantity must not be negative");
        }
    }
}
