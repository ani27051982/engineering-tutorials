package behavioral.strategy;

/**
 * A fixed discount per unit once the quantity reaches a threshold:
 * {@code quantity >= threshold ? (unit - discount) * quantity : unit * quantity}.
 * The discounted unit price is floored at zero so a large discount can never make us pay the
 * customer.
 *
 * @author Animesh Kumar Dubey
 */
public final class BulkDiscount implements PricingStrategy {

    private final int threshold;
    private final long discountCents;

    /**
     * Creates the strategy.
     *
     * @param threshold minimum quantity for the discount, at least 1
     * @param discountCents discount per unit in cents, not negative
     * @throws IllegalArgumentException for a threshold below 1 or a negative discount
     */
    public BulkDiscount(int threshold, long discountCents) {
        if (threshold < 1 || discountCents < 0) {
            throw new IllegalArgumentException("threshold must be >= 1 and discount >= 0");
        }
        this.threshold = threshold;
        this.discountCents = discountCents;
    }

    @Override
    public long totalCents(long unitPriceCents, int quantity) {
        PricingStrategy.requireValid(unitPriceCents, quantity);
        if (quantity >= threshold) {
            return Math.multiplyExact(Math.max(0, unitPriceCents - discountCents), (long) quantity);
        }
        return Math.multiplyExact(unitPriceCents, (long) quantity);
    }
}
