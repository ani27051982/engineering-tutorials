package unit.behavioral.strategy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import behavioral.strategy.BulkDiscount;
import behavioral.strategy.Checkout;
import behavioral.strategy.PercentageDiscount;
import behavioral.strategy.PricingStrategies;
import behavioral.strategy.RegularPricing;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for PricingStrategy.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class PricingStrategyTest {

    @Test
    void regularMultiplies() {
        assertEquals(5997, new RegularPricing().totalCents(1999, 3));
        assertEquals(0, new RegularPricing().totalCents(1999, 0));
    }

    @Test
    void percentageRoundsHalfUp() {
        // 333 * 0.85 = 283.05 -> 283; 1999 * 3 * 0.9 = 5397.3 -> 5397; 5 * 0.5 = 2.5 -> 3
        assertEquals(283, new PercentageDiscount(15).totalCents(333, 1));
        assertEquals(5397, new PercentageDiscount(10).totalCents(1999, 3));
        assertEquals(3, new PercentageDiscount(50).totalCents(5, 1));
        assertEquals(0, new PercentageDiscount(100).totalCents(999, 2));
    }

    @Test
    void bulkAppliesFromTheThresholdInclusive() {
        BulkDiscount bulk = new BulkDiscount(10, 100);
        assertEquals(9000, bulk.totalCents(1000, 9));
        assertEquals(9000, bulk.totalCents(1000, 10));
        assertEquals(9900, bulk.totalCents(1000, 11));
    }

    @Test
    void bulkNeverGoesNegative() {
        assertEquals(0, new BulkDiscount(1, 500).totalCents(300, 4));
    }

    @Test
    void aTotalThatDoesNotFitInALongIsAnErrorNotAWrongPrice() {
        long price = Long.MAX_VALUE / 2;
        assertThrows(ArithmeticException.class, () -> new RegularPricing().totalCents(price, 3));
        assertThrows(ArithmeticException.class, () -> new BulkDiscount(1, 1).totalCents(price, 3));
        assertThrows(ArithmeticException.class, () -> new BulkDiscount(10, 1).totalCents(price, 3));
        assertThrows(ArithmeticException.class, () -> new PercentageDiscount(10).totalCents(price, 1));
    }

    @Test
    void checkoutSwapsStrategiesAtRunTime() {
        Checkout checkout = new Checkout(new RegularPricing());
        assertEquals(2000, checkout.total(1000, 2));
        checkout.setStrategy(new PercentageDiscount(25));
        assertEquals(1500, checkout.total(1000, 2));
    }

    @Test
    void fromNameAndValidation() {
        assertEquals(9000, PricingStrategies.fromName("bulk", Map.of("threshold", 10, "discount_cents", 100))
                .totalCents(1000, 10));
        assertThrows(IllegalArgumentException.class, () -> PricingStrategies.fromName("bogo", Map.of()));
        assertThrows(IllegalArgumentException.class, () -> PricingStrategies.fromName("percentage", Map.of()));
        assertThrows(IllegalArgumentException.class, () -> new PercentageDiscount(101));
        assertThrows(IllegalArgumentException.class, () -> new RegularPricing().totalCents(-1, 1));
        assertThrows(IllegalArgumentException.class, () -> new Checkout(null));
    }
}
