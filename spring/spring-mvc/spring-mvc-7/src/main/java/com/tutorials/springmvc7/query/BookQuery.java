package com.tutorials.springmvc7.query;

import java.util.Locale;
import java.util.function.Predicate;

import com.tutorials.springmvc7.catalog.Book;
import com.tutorials.springmvc7.catalog.Genre;

import org.jspecify.annotations.Nullable;

/**
 * Search criteria sent as the BODY of an HTTP {@code QUERY} request. Every criterion is optional
 * ({@code @Nullable}); absent criteria match everything.
 *
 * <p>Why a body instead of query parameters? Real search forms grow: nested filters, lists of
 * values, long free text. URLs have practical length limits and end up in logs. QUERY lets the
 * criteria travel in a body while keeping GET's semantics (safe, idempotent, cacheable), which a
 * POST cannot promise.
 *
 * @param titleContains   case-insensitive fragment of the title
 * @param author          case-insensitive fragment of the author string
 * @param publishedAfter  only books published strictly after this year
 * @param genre           only this genre
 * @param limit           maximum number of results (default 10, at most 50)
 * @author Animesh Kumar Dubey
 */
public record BookQuery(@Nullable String titleContains, @Nullable String author, @Nullable Integer publishedAfter,
                        @Nullable Genre genre, @Nullable Integer limit) {

    /** Default page size when {@code limit} is absent. */
    public static final int DEFAULT_LIMIT = 10;

    /** Upper bound so a client cannot ask for everything at once. */
    public static final int MAX_LIMIT = 50;

    /**
     * Turns the criteria into one predicate; each absent criterion contributes "always true".
     *
     * @return the combined filter
     */
    public Predicate<Book> toPredicate() {
        Predicate<Book> filter = book -> true;
        // Local copies: a checker can then prove they are non-null inside the lambdas.
        String title = titleContains;
        if (title != null && !title.isBlank()) {
            String needle = title.toLowerCase(Locale.ROOT);
            filter = filter.and(b -> b.title().toLowerCase(Locale.ROOT).contains(needle));
        }
        String who = author;
        if (who != null && !who.isBlank()) {
            String needle = who.toLowerCase(Locale.ROOT);
            filter = filter.and(b -> b.author().toLowerCase(Locale.ROOT).contains(needle));
        }
        Integer after = publishedAfter;
        if (after != null) {
            filter = filter.and(b -> b.year() > after);
        }
        Genre shelf = genre;
        if (shelf != null) {
            filter = filter.and(b -> b.genre() == shelf);
        }
        return filter;
    }

    /**
     * @return the limit to apply: default when absent, clamped to [1, MAX_LIMIT]
     */
    public int effectiveLimit() {
        Integer requested = limit;
        if (requested == null) {
            return DEFAULT_LIMIT;
        }
        return Math.max(1, Math.min(MAX_LIMIT, requested));
    }
}
