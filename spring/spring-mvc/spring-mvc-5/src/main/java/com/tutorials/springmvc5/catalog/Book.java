package com.tutorials.springmvc5.catalog;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;

import java.util.Objects;

/**
 * One book in the catalogue: an immutable value object, written the Java 8 way (no records yet).
 *
 * <p>Spring 5 raised the baseline to Java 8, so the tutorial uses Java 8 idioms everywhere:
 * final fields, a {@code @JsonCreator} constructor so Jackson can build the object without
 * setters, {@link java.util.Optional} in the repository and streams in the service. Java 16
 * records (shown in the spring-mvc-6 module) remove most of this boilerplate.
 *
 * @author Animesh Kumar Dubey
 */
// Fixed property order: JSON output (and therefore the golden files) must not depend on
// reflection order, which the JVM does not guarantee.
@JsonPropertyOrder({"id", "title", "author", "isbn", "year"})
public final class Book {

    /** Database-style identifier; {@code null} until the repository saves the book. */
    private final Long id;
    private final String title;
    private final String author;
    /** ISBN-13 in its canonical form (digits only, see {@link #canonicalIsbn(String)}). */
    private final String isbn;
    private final int year;

    /**
     * Creates a book. Jackson calls this constructor too: each parameter is bound by name
     * through {@link JsonProperty}, which is how immutable objects are deserialised in Java 8.
     *
     * @param id     identifier or {@code null} for a book that is not saved yet
     * @param title  title shown to readers
     * @param author author's full name
     * @param isbn   ISBN-13, with or without hyphens
     * @param year   year of publication
     */
    @JsonCreator
    public Book(@JsonProperty("id") Long id,
                @JsonProperty("title") String title,
                @JsonProperty("author") String author,
                @JsonProperty("isbn") String isbn,
                @JsonProperty("year") int year) {
        this.id = id;
        // Objects.requireNonNull (Java 7+) fails fast with a clear message instead of a later NPE.
        this.title = Objects.requireNonNull(title, "title");
        this.author = Objects.requireNonNull(author, "author");
        this.isbn = canonicalIsbn(Objects.requireNonNull(isbn, "isbn"));
        this.year = year;
    }

    /**
     * Factory for a book that has not been stored yet (no id).
     *
     * @param title  title
     * @param author author
     * @param isbn   ISBN-13
     * @param year   publication year
     * @return a new unsaved book
     */
    public static Book unsaved(String title, String author, String isbn, int year) {
        return new Book(null, title, author, isbn, year);
    }

    /**
     * Returns a copy with the given id; used by the repository when it saves the book.
     * Immutable objects are never changed in place, a changed copy is made instead.
     *
     * @param newId the id to assign
     * @return a copy carrying {@code newId}
     */
    public Book withId(long newId) {
        return new Book(newId, title, author, isbn, year);
    }

    /**
     * Strips hyphens and spaces so "978-0-13-468599-1" and "9780134685991" are the same ISBN.
     *
     * @param isbn raw ISBN as typed by a user
     * @return digits only
     */
    public static String canonicalIsbn(String isbn) {
        return isbn.replaceAll("[\\s-]", "");
    }

    /** @return the id, or {@code null} for an unsaved book */
    public Long getId() {
        return id;
    }

    /** @return the title */
    public String getTitle() {
        return title;
    }

    /** @return the author */
    public String getAuthor() {
        return author;
    }

    /** @return the canonical ISBN-13 */
    public String getIsbn() {
        return isbn;
    }

    /** @return the publication year */
    public int getYear() {
        return year;
    }

    // equals/hashCode cover every field: two Book values are equal when all their data is equal.
    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof Book)) {
            return false;
        }
        Book other = (Book) o;
        return year == other.year && Objects.equals(id, other.id) && title.equals(other.title)
                && author.equals(other.author) && isbn.equals(other.isbn);
    }

    @Override
    public int hashCode() {
        return Objects.hash(id, title, author, isbn, year);
    }

    @Override
    public String toString() {
        return "Book{id=" + id + ", title='" + title + "', author='" + author + "', isbn=" + isbn + ", year=" + year + '}';
    }
}
