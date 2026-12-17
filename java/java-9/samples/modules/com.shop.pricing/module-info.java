/**
 * Sample module for the JPMS lesson: the pricing API.
 *
 * <p>It exports only the {@code api} package. The {@code internal} package is public Java code
 * but NOT exported, so no other module can use it (strong encapsulation). It declares that it
 * {@code uses} the PriceRule service, which other modules may provide.
 *
 * @author Animesh Kumar Dubey
 */
module com.shop.pricing {
    exports com.shop.pricing.api;   // visible to modules that require com.shop.pricing
    uses com.shop.pricing.api.PriceRule; // ServiceLoader may look this service up
}
