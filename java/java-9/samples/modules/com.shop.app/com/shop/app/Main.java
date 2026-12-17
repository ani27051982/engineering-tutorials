package com.shop.app;

import com.shop.pricing.api.PriceRule;
import com.shop.pricing.api.Pricing;
import java.util.stream.Collectors;

/**
 * Entry point of the sample, launched with {@code java --module-path out -m com.shop.app/com.shop.app.Main}.
 * Prints facts that prove it really runs as a named module.
 *
 * @author Animesh Kumar Dubey
 */
public final class Main {

    private Main() {
    }

    /**
     * Prints the module name, the discovered rules and a final price.
     *
     * @param args unused
     */
    public static void main(String[] args) {
        System.out.println("running in module: " + Main.class.getModule().getName());
        System.out.println("rules: " + Pricing.rules().stream().map(PriceRule::name).collect(Collectors.toList()));
        System.out.println("final price of 1999: " + Pricing.finalPrice(1999));
        // The internal package of com.shop.pricing is not exported, so reflection is refused too.
        System.out.println("pricing exports internal: "
                + PriceRule.class.getModule().isExported("com.shop.pricing.internal"));
    }
}
