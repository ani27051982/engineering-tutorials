package com.tutorials.springboot4.httpclients;

import java.math.BigDecimal;

/**
 * Answer of the external pricing service (its API version 2.0).
 *
 * @param isbn     the priced ISBN
 * @param amount   price
 * @param currency ISO 4217 code
 * @author Animesh Kumar Dubey
 */
public record PriceQuote(String isbn, BigDecimal amount, String currency) {
}
