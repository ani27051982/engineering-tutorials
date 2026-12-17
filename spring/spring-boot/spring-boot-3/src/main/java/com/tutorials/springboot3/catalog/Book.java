package com.tutorials.springboot3.catalog;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * JPA entity for one catalogued book (table {@code books}).
 *
 * <p>The only difference from the Boot 2 version is the import: {@code jakarta.persistence} instead of
 * {@code javax.persistence}. Jakarta EE 9 renamed every package when Java EE moved to the Eclipse
 * Foundation, and Boot 3 / Framework 6 require the new names. Entities stay classes (not records)
 * because JPA needs a no-arg constructor and mutable state for dirty checking.
 *
 * @author Animesh Kumar Dubey
 */
@Entity
@Table(name = "books")
public class Book {

    /** Database-generated surrogate key. */
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** Normalised 13-digit ISBN, unique. */
    @Column(nullable = false, unique = true, length = 13)
    private String isbn;

    @Column(nullable = false)
    private String title;

    @Column(nullable = false)
    private String author;

    @Column(name = "published_year", nullable = false)
    private int publishedYear;

    @Column(nullable = false)
    private int copies;

    /** For JPA only. */
    protected Book() {
    }

    /**
     * @param isbn          normalised ISBN-13
     * @param title         title
     * @param author        author
     * @param publishedYear year of publication
     * @param copies        copies owned
     */
    public Book(String isbn, String title, String author, int publishedYear, int copies) {
        this.isbn = isbn;
        this.title = title;
        this.author = author;
        this.publishedYear = publishedYear;
        this.copies = copies;
    }

    /** @return id, {@code null} before the first save */
    public Long getId() {
        return id;
    }

    /** @return normalised ISBN */
    public String getIsbn() {
        return isbn;
    }

    /** @return title */
    public String getTitle() {
        return title;
    }

    /** @return author */
    public String getAuthor() {
        return author;
    }

    /** @return year of publication */
    public int getPublishedYear() {
        return publishedYear;
    }

    /** @return copies owned */
    public int getCopies() {
        return copies;
    }
}
