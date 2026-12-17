package behavioral.strategy;

import java.util.Map;

/**
 * Picks a strategy by name at run time, for example from configuration or from the shared
 * {@code strategy.json} fixture: {@code regular}, {@code percentage} (param {@code percent}) and
 * {@code bulk} (params {@code threshold}, {@code discount_cents}).
 *
 * @author Animesh Kumar Dubey
 */
public final class PricingStrategies {

    private PricingStrategies() {
    }

    /**
     * Creates a strategy from its name and integer parameters.
     *
     * @param name strategy name
     * @param params parameters for that strategy
     * @return the strategy
     * @throws IllegalArgumentException for an unknown name or a missing parameter
     */
    public static PricingStrategy fromName(String name, Map<String, Integer> params) {
        return switch (name) {
            case "regular" -> new RegularPricing();
            case "percentage" -> new PercentageDiscount(require(params, "percent"));
            case "bulk" -> new BulkDiscount(require(params, "threshold"), require(params, "discount_cents"));
            default -> throw new IllegalArgumentException("unknown strategy: " + name);
        };
    }

    private static int require(Map<String, Integer> params, String key) {
        Integer value = params.get(key);
        if (value == null) {
            throw new IllegalArgumentException("missing parameter: " + key);
        }
        return value;
    }
}
