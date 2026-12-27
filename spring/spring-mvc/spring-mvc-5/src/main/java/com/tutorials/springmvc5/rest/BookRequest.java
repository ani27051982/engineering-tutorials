package com.tutorials.springmvc5.rest;

import com.tutorials.springmvc5.catalog.Book;
import com.tutorials.springmvc5.validation.ValidIsbn;

import javax.validation.constraints.Max;
import javax.validation.constraints.Min;
import javax.validation.constraints.NotBlank;
import javax.validation.constraints.NotNull;
import javax.validation.constraints.Pattern;
import javax.validation.constraints.Size;

/**
 * Request body for creating or replacing a book, with its validation rules.
 *
 * <p>A separate request type (instead of binding straight into {@link Book}) keeps the API
 * contract apart from the domain model: clients cannot send an {@code id}, and every rule is
 * declared right next to the field it checks. It is a classic mutable JavaBean because that is
 * what Jackson 2 and Bean Validation bind most easily on Java 8.
 *
 * @author Animesh Kumar Dubey
 */
public class BookRequest {

    /** Any text without U+0000, which is legal in JSON but not in a PostgreSQL text column. */
    private static final String NO_NUL = "[^\\x00]*";

    // @NotBlank (Bean Validation 2.0, new with Spring 5's Hibernate Validator 6) = not null and
    // not only whitespace. @Size caps the length so a client cannot send a 10 MB title.
    @NotBlank
    @Size(max = 200)
    @Pattern(regexp = NO_NUL, message = "must not contain the NUL character")
    private String title;

    @NotBlank
    @Size(max = 100)
    @Pattern(regexp = NO_NUL, message = "must not contain the NUL character")
    private String author;

    // Two separate rules on purpose: "missing" and "malformed" get different messages.
    @NotBlank
    @ValidIsbn
    private String isbn;

    // Integer (not int) so a missing value is null and @NotNull can report it.
    @NotNull
    @Min(1450) // printing press; nothing older is a "book" for this catalogue
    @Max(2100)
    private Integer year;

    /** Needed by Jackson, which creates the object and then calls the setters. */
    public BookRequest() {
    }

    /**
     * Convenience constructor for tests and examples.
     *
     * @param title  title
     * @param author author
     * @param isbn   ISBN-13
     * @param year   publication year
     */
    public BookRequest(String title, String author, String isbn, Integer year) {
        this.title = title;
        this.author = author;
        this.isbn = isbn;
        this.year = year;
    }

    /**
     * Converts the validated request into a domain object (call only after validation passed).
     *
     * @return an unsaved {@link Book}
     */
    public Book toBook() {
        return Book.unsaved(title.trim(), author.trim(), isbn, year);
    }

    /** @return the title */
    public String getTitle() {
        return title;
    }

    /** @param title the title */
    public void setTitle(String title) {
        this.title = title;
    }

    /** @return the author */
    public String getAuthor() {
        return author;
    }

    /** @param author the author */
    public void setAuthor(String author) {
        this.author = author;
    }

    /** @return the ISBN */
    public String getIsbn() {
        return isbn;
    }

    /** @param isbn the ISBN */
    public void setIsbn(String isbn) {
        this.isbn = isbn;
    }

    /** @return the publication year */
    public Integer getYear() {
        return year;
    }

    /** @param year the publication year */
    public void setYear(Integer year) {
        this.year = year;
    }
}
