package com.tutorials.parking.pricing;

/**
 * One pricing rule. The engine runs a list of them in order (a pipeline of strategies), so a
 * site can add "first hour free on Sundays" without touching the others, and every rule
 * explains itself with a receipt line.
 *
 * @author Animesh Kumar Dubey
 */
public interface PricingRule {

    /** @return short name, shown on receipt lines */
    String name();

    /**
     * Reads and updates the context.
     *
     * @param c context
     * @param t tariff
     */
    void apply(PricingContext c, Tariff t);
}
