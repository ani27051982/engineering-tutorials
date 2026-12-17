package com.tutorials.springboot3.httpclient;

import com.tutorials.springboot3.catalog.BookResponse;

/**
 * Response of {@code GET /api/books/{id}/price}: a book and its quote ({@code null} when unpriced).
 *
 * @param book  the catalogued book
 * @param price the quote, or {@code null}
 * @author Animesh Kumar Dubey
 */
public record PricedBook(BookResponse book, PriceQuote price) {
}
