/**
 * Sample that MUST NOT compile: it reaches into a package that com.shop.pricing does not export.
 * ModulesIntegrationTest compiles it against the pricing module and expects the error
 * "package com.shop.pricing.internal is not visible".
 *
 * @author Animesh Kumar Dubey
 */
module com.shop.hacker {
    requires com.shop.pricing;
}
