package com.tutorials.springmvc7.catalog;

import java.time.LocalDate;
import java.util.Objects;

import org.jspecify.annotations.Nullable;

/**
 * One book in the catalogue: an immutable Java record.
 *
 * <p>The package is {@code @NullMarked}, so every component is non-null except {@code subtitle},
 * which is explicitly {@code @Nullable}: many books simply have no subtitle. The compact
 * constructor enforces the non-null contract at runtime too, because annotations alone do not
 * stop a caller from passing null.
 *
 * <p>{@code addedOn} is a {@link LocalDate}: Jackson 3 supports java.time out of the box (no
 * extra module) and writes it as an ISO string such as {@code "2024-03-01"}.
 *
 * @param id        catalogue id, assigned by the repository
 * @param isbn      13-digit ISBN
 * @param title     main title
 * @param subtitle  optional subtitle, {@code null} when the book has none
 * @param author    author or authors, several names joined with " &amp; "
 * @param year      year of publication
 * @param genre     the shelf
 * @param addedOn   the day the book entered the catalogue
 * @author Animesh Kumar Dubey
 */
public record Book(long id, String isbn, String title, @Nullable String subtitle, String author,
                   int year, Genre genre, LocalDate addedOn) {

    /** Validates the non-null components (the record's canonical constructor runs this first). */
    public Book {
        Objects.requireNonNull(isbn, "isbn");
        Objects.requireNonNull(title, "title");
        Objects.requireNonNull(author, "author");
        Objects.requireNonNull(genre, "genre");
        Objects.requireNonNull(addedOn, "addedOn");
    }

    /**
     * Returns a copy with another id (the repository uses it when it stores a new book).
     *
     * @param newId the id to assign
     * @return the same book with {@code newId}
     */
    public Book withId(long newId) {
        return new Book(newId, isbn, title, subtitle, author, year, genre, addedOn);
    }
}
