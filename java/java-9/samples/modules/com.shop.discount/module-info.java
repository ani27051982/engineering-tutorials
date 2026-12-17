/**
 * Sample module that PROVIDES an implementation of the PriceRule service. Nothing is exported:
 * consumers only ever see it through ServiceLoader.
 *
 * @author Animesh Kumar Dubey
 */
module com.shop.discount {
    requires com.shop.pricing; // needed to implement PriceRule
    provides com.shop.pricing.api.PriceRule with com.shop.discount.TenPercentOff;
}
