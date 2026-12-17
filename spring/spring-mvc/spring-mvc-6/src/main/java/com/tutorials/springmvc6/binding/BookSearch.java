package com.tutorials.springmvc6.binding;

import com.tutorials.springmvc6.catalog.BookService.SortOrder;
import org.springframework.web.bind.annotation.BindParam;

/**
 * Search criteria bound from query parameters into an immutable record.
 *
 * <p>Spring MVC binds a non-simple controller parameter (implicitly {@code @ModelAttribute})
 * through its constructor when it has no default constructor: that is how records are bound.
 * Spring 6.1 extended this <em>constructor binding</em>:
 * <ul>
 *   <li>nested objects are created through their constructors too ({@code years.from=2000}
 *       builds the nested {@link YearRange} record);</li>
 *   <li>{@link BindParam} maps a constructor parameter to a differently named request parameter
 *       ({@code ?q=bloch} fills {@code author}).</li>
 * </ul>
 * Binding through the constructor means no setters and no partially filled objects.
 *
 * @param author free-text author filter, request parameter {@code q}
 * @param years  optional publication year range
 * @param sort   result order, {@code ID}, {@code TITLE} or {@code YEAR} (default {@code ID})
 * @author Animesh Kumar Dubey
 */
public record BookSearch(@BindParam("q") String author, YearRange years, SortOrder sort) {

    /** Compact constructor: fills in defaults for absent parameters. */
    public BookSearch {
        if (sort == null) {
            sort = SortOrder.ID;
        }
        if (years == null) {
            years = new YearRange(null, null);
        }
    }
}
