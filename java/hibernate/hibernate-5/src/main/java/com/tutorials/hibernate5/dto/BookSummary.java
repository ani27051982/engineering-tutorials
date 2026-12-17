package com.tutorials.hibernate5.dto;

import java.math.BigDecimal;
import java.util.Objects;

/**
 * A read-only projection of a book: what a list screen needs, nothing more.
 *
 * <p>Hibernate 5 fills it from HQL ({@code select new ...}), Criteria ({@code cb.construct})
 * and native SQL ({@code @ConstructorResult}). Projections are not managed entities: no dirty
 * checking, no lazy loading, smaller queries.
 *
 * <p>The 6 and 7 modules use a record. Java 11 has no records, so this is a plain immutable
 * class with the same accessor names ({@code title()}, {@code authorName()}, {@code price()}).
 *
 * @author Animesh Kumar Dubey
 */
public final class BookSummary {

    private final String title;
    private final String authorName;
    private final BigDecimal price;

    /**
     * @param title book title
     * @param authorName the author's name
     * @param price the price
     */
    public BookSummary(String title, String authorName, BigDecimal price) {
        this.title = title;
        this.authorName = authorName;
        this.price = price;
    }

    /** @return book title */
    public String title() {
        return title;
    }

    /** @return the author's name */
    public String authorName() {
        return authorName;
    }

    /** @return the price */
    public BigDecimal price() {
        return price;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof BookSummary)) {
            return false;
        }
        BookSummary other = (BookSummary) o;
        return Objects.equals(title, other.title)
                && Objects.equals(authorName, other.authorName)
                && Objects.equals(price, other.price);
    }

    @Override
    public int hashCode() {
        return Objects.hash(title, authorName, price);
    }

    /** @return "title by author (price)", the form the demos print */
    @Override
    public String toString() {
        return title + " by " + authorName + " (" + price + ")";
    }
}
