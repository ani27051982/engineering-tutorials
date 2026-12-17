package com.example.shop;

/**
 * Computes order totals with a percentage discount (sample for JEP 413 {@code @snippet}).
 *
 * <p>Inline snippet: the code lives in this comment. {@code @highlight} renders the matching
 * text in bold; the markup comment itself is not shown.
 * {@snippet :
 * PriceCalculator calculator = new PriceCalculator(10);   // 10 % off
 * long total = calculator.totalCents(2, 1_999);           // @highlight substring="totalCents"
 * }
 *
 * <p>External snippet: only the {@code checkout} region of {@code CheckoutExample.java} in
 * the {@code snippet-files} folder. That file is real, compilable code.
 * {@snippet class="CheckoutExample" region="checkout"}
 *
 * @author Animesh Kumar Dubey
 */
public class PriceCalculator {

    private final int discountPercent;

    /**
     * Creates a calculator.
     *
     * @param discountPercent discount between 0 and 100
     */
    public PriceCalculator(int discountPercent) {
        if (discountPercent < 0 || discountPercent > 100) {
            throw new IllegalArgumentException("discount must be 0..100");
        }
        this.discountPercent = discountPercent;
    }

    /**
     * Total for {@code quantity} items of {@code unitCents}, discount applied, rounded down.
     *
     * @param quantity  number of items
     * @param unitCents price of one item in cents
     * @return the total in cents
     */
    public long totalCents(int quantity, long unitCents) {
        long gross = quantity * unitCents;
        return gross * (100 - discountPercent) / 100;
    }
}
