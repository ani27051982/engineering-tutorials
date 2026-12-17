package com.tutorials.springmvc7.resilience;

/**
 * Stock answer for one book.
 *
 * @param bookId catalogue id
 * @param copies copies on the shelf
 * @author Animesh Kumar Dubey
 */
public record StockLevel(long bookId, int copies) {
}
