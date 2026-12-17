package com.tutorials.springmvc6.catalog;

import java.util.Objects;

/**
 * One book in the catalogue, as a Java 16+ {@code record}.
 *
 * <p>Compare with the hand-written {@code Book} class of spring-mvc-5: a record gives the
 * constructor, accessors ({@code title()}, not {@code getTitle()}), {@code equals},
 * {@code hashCode} and {@code toString} for free. Jackson 2.12+ reads and writes records
 * without any annotation, and the JSON property order is the component order, so output is
 * deterministic.
 *
 * @param id     identifier, {@code null} until the repository saves the book
 * @param title  title shown to readers
 * @param author author's full name
 * @param isbn   ISBN-13 in canonical form (digits only)
 * @param year   year of publication
 * @author Animesh Kumar Dubey
 */
public record Book(Long id, String title, String author, String isbn, int year) {

    /**
     * Compact canonical constructor: runs before the fields are assigned, so it can validate
     * and normalise the arguments (here: required values and the canonical ISBN).
     */
    public Book {
        Objects.requireNonNull(title, "title");
        Objects.requireNonNull(author, "author");
        isbn = canonicalIsbn(Objects.requireNonNull(isbn, "isbn"));
    }

    /**
     * @param title  title
     * @param author author
     * @param isbn   ISBN-13, hyphens allowed
     * @param year   publication year
     * @return a book that has not been stored yet
     */
    public static Book unsaved(String title, String author, String isbn, int year) {
        return new Book(null, title, author, isbn, year);
    }

    /**
     * Records are immutable; "changing" one means creating a copy ("wither" method).
     *
     * @param newId the id to assign
     * @return a copy carrying {@code newId}
     */
    public Book withId(long newId) {
        return new Book(newId, title, author, isbn, year);
    }

    /**
     * @param isbn raw ISBN, possibly with hyphens or spaces
     * @return digits only
     */
    public static String canonicalIsbn(String isbn) {
        return isbn.replaceAll("[\\s-]", "");
    }
}
