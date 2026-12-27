package behavioral.strategy;

/**
 * A percentage off the whole order, rounded half up to the nearest cent using integer maths only:
 * {@code (base * (100 - percent) + 50) / 100}. Adding 50 before the integer division turns
 * truncation into rounding (for non-negative values).
 *
 * @author Animesh Kumar Dubey
 */
public final class PercentageDiscount implements PricingStrategy {

    private final int percent;

    /**
     * Creates the strategy.
     *
     * @param percent discount from 0 to 100 inclusive
     * @throws IllegalArgumentException if the percent is outside 0..100
     */
    public PercentageDiscount(int percent) {
        if (percent < 0 || percent > 100) {
            throw new IllegalArgumentException("percent must be 0..100: " + percent);
        }
        this.percent = percent;
    }

    @Override
    public long totalCents(long unitPriceCents, int quantity) {
        PricingStrategy.requireValid(unitPriceCents, quantity);
        long base = Math.multiplyExact(unitPriceCents, (long) quantity);
        return Math.addExact(Math.multiplyExact(base, 100L - percent), 50L) / 100;
    }
}
