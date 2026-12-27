package com.tutorials.springboot4.httpclients;

import java.math.BigDecimal;

import org.jspecify.annotations.Nullable;

/**
 * Answer of the external pricing service (its API version 2.0). Another program writes it, so nothing
 * guarantees that a price is present: the components that may be missing are {@code @Nullable}.
 *
 * @param isbn     the priced ISBN
 * @param amount   price
 * @param currency ISO 4217 code
 * @author Animesh Kumar Dubey
 */
public record PriceQuote(@Nullable String isbn, @Nullable BigDecimal amount, @Nullable String currency) {
}
