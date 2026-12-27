package com.tutorials.springmvc7.versioning;

import com.tutorials.springmvc7.catalog.Genre;

import org.jspecify.annotations.Nullable;

/**
 * Body of {@code POST /api/books} (version 2.0 only). Bound by Jackson 3 straight into the
 * record's canonical constructor.
 *
 * <p>Fields a client may omit are {@code @Nullable}; the service then applies its rules and
 * reports a 400 problem for anything missing.
 *
 * @param isbn     13 digits
 * @param title    main title
 * @param subtitle optional subtitle
 * @param authors  author names
 * @param year     publication year
 * @param genre    shelf
 * @author Animesh Kumar Dubey
 */
public record NewBookRequest(@Nullable String isbn, @Nullable String title, @Nullable String subtitle,
                             java.util.@Nullable List<@Nullable String> authors, int year, @Nullable Genre genre) {
}
