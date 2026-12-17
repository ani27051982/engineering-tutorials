package com.tutorials.hibernate7.dto;

/**
 * An aggregate per author: how many books and their average price.
 *
 * @param author the author's name
 * @param books number of books
 * @param averagePrice average price (JPA's avg() always returns a Double)
 * @author Animesh Kumar Dubey
 */
public record AuthorStats(String author, long books, double averagePrice) {

    /** @return "author: n books, avg 12.34" with two decimals, independent of the locale */
    @Override
    public String toString() {
        return author + ": " + books + " books, avg " + String.format(java.util.Locale.ROOT, "%.2f", averagePrice);
    }
}
