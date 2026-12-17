package com.tutorials.springboot3.httpclient;

import java.math.BigDecimal;

/**
 * A price returned by the (external) pricing service: {@code {"isbn":"...","amount":42.50,"currency":"EUR"}}.
 *
 * @param isbn     the book
 * @param amount   price; {@link BigDecimal} because money must not be a binary floating-point number
 * @param currency ISO 4217 code
 * @author Animesh Kumar Dubey
 */
public record PriceQuote(String isbn, BigDecimal amount, String currency) {
}
