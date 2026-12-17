/**
 * Sample application module: requires the pricing API and nothing else. It never mentions the
 * discount module; the discount is found at runtime through the service binding.
 *
 * @author Animesh Kumar Dubey
 */
module com.shop.app {
    requires com.shop.pricing;
}
