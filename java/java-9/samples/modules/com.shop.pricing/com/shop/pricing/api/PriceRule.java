package com.shop.pricing.api;

/**
 * Service interface of the sample: a rule that adjusts a price in cents.
 *
 * @author Animesh Kumar Dubey
 */
public interface PriceRule {
    /**
     * Name used when listing the rules.
     *
     * @return the rule name
     */
    String name();

    /**
     * Applies the rule.
     *
     * @param cents the price in cents
     * @return the adjusted price in cents
     */
    long apply(long cents);
}
