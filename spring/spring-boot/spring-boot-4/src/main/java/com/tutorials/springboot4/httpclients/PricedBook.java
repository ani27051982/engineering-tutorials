package com.tutorials.springboot4.httpclients;

import java.math.BigDecimal;

/**
 * A book with its current price.
 *
 * @param bookId   catalogue id
 * @param title    title
 * @param amount   price
 * @param currency ISO 4217 code
 * @author Animesh Kumar Dubey
 */
public record PricedBook(long bookId, String title, BigDecimal amount, String currency) {
}
