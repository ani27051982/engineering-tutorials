package com.tutorials.springmvc6.rest;

import com.tutorials.springmvc6.catalog.Book;
import com.tutorials.springmvc6.validation.ValidIsbn;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * Request body for creating or replacing a book: a record with its validation rules on the
 * components.
 *
 * <p>Constraint annotations on record components are propagated by the compiler to the
 * generated fields, so Hibernate Validator checks them exactly like annotated JavaBean fields
 * (compare the 120-line JavaBean in spring-mvc-5). Jackson 2.12+ creates the record through its
 * canonical constructor.
 *
 * @param title  required, at most 200 characters
 * @param author required, at most 100 characters
 * @param isbn   required, valid ISBN-13
 * @param year   required, 1450..2100
 * @author Animesh Kumar Dubey
 */
public record BookRequest(
        @NotBlank @Size(max = 200) @Pattern(regexp = BookRequest.NO_NUL, message = BookRequest.NUL_FOUND) String title,
        @NotBlank @Size(max = 100) @Pattern(regexp = BookRequest.NO_NUL, message = BookRequest.NUL_FOUND) String author,
        @NotBlank @ValidIsbn String isbn,
        @NotNull @Min(1450) @Max(2100) Integer year) {

    /** Any text without U+0000, which is legal in JSON but not in a PostgreSQL text column. */
    private static final String NO_NUL = "[^\\x00]*";
    private static final String NUL_FOUND = "must not contain the NUL character";

    /**
     * Strips the text before it is validated. {@code @NotBlank} trims with {@code String.trim()},
     * which knows only ASCII spaces: a title of one U+2003 (EM SPACE) would pass and then be
     * stored as an empty string. {@code strip()} (Java 11) knows every Unicode space.
     */
    public BookRequest {
        title = title == null ? null : title.strip();
        author = author == null ? null : author.strip();
    }

    /**
     * Converts the validated request into a domain object.
     *
     * @return an unsaved {@link Book}
     */
    public Book toBook() {
        return Book.unsaved(title, author, isbn, year);
    }
}
