package com.tutorials.hibernate7.dto;

import java.math.BigDecimal;

/**
 * A read-only projection of a book: what a list screen needs, nothing more.
 *
 * <p>Records are ideal DTOs: Hibernate (6 and 7) fills them from HQL ({@code select new ...}), Criteria
 * ({@code cb.construct}) and native SQL ({@code @ConstructorResult}). Projections are not
 * managed entities: no dirty checking, no lazy loading, smaller queries.
 *
 * @param title book title
 * @param authorName the author's name
 * @param price the price
 * @author Animesh Kumar Dubey
 */
public record BookSummary(String title, String authorName, BigDecimal price) {

    /** @return "title by author (price)", the form the demos print */
    @Override
    public String toString() {
        return title + " by " + authorName + " (" + price + ")";
    }
}
