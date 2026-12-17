package com.tutorials.hibernate5.dto;

import java.util.Locale;
import java.util.Objects;

/**
 * An aggregate per author: how many books and their average price.
 *
 * <p>The 6 and 7 modules use a record here. This module targets Java 11, which has no records,
 * so it is a plain immutable class. The accessor names match the record's ({@code author()},
 * {@code books()}, {@code averagePrice()}) so the lessons read the same in all three modules.
 *
 * <p>Hibernate 5 matches {@code select new} constructor arguments by type: {@code count()} is a
 * Long and {@code avg()} a Double, and 5 accepts the primitive {@code long} and {@code double}
 * parameters for them.
 *
 * @author Animesh Kumar Dubey
 */
public final class AuthorStats {

    private final String author;
    private final long books;
    private final double averagePrice;

    /**
     * @param author the author's name
     * @param books number of books
     * @param averagePrice average price (JPA's avg() always returns a Double)
     */
    public AuthorStats(String author, long books, double averagePrice) {
        this.author = author;
        this.books = books;
        this.averagePrice = averagePrice;
    }

    /** @return the author's name */
    public String author() {
        return author;
    }

    /** @return number of books */
    public long books() {
        return books;
    }

    /** @return average price */
    public double averagePrice() {
        return averagePrice;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof AuthorStats)) {
            return false;
        }
        AuthorStats other = (AuthorStats) o;
        return books == other.books
                && Double.compare(averagePrice, other.averagePrice) == 0
                && Objects.equals(author, other.author);
    }

    @Override
    public int hashCode() {
        return Objects.hash(author, books, averagePrice);
    }

    /** @return "author: n books, avg 12.34" with two decimals, independent of the locale */
    @Override
    public String toString() {
        return author + ": " + books + " books, avg " + String.format(Locale.ROOT, "%.2f", averagePrice);
    }
}
