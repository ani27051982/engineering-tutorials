package com.shop.discount;

import com.shop.pricing.api.PriceRule;

/**
 * Service provider: 10 percent off. Needs a public no-arg constructor (or a static provider()
 * method) so ServiceLoader can create it.
 *
 * @author Animesh Kumar Dubey
 */
public final class TenPercentOff implements PriceRule {

    /** Creates the rule; called by ServiceLoader. */
    public TenPercentOff() {
    }

    @Override
    public String name() {
        return "ten-percent-off";
    }

    @Override
    public long apply(long cents) {
        return cents - cents / 10;
    }
}
