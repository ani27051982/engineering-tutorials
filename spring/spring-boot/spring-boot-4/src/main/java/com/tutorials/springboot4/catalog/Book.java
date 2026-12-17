package com.tutorials.springboot4.catalog;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import org.jspecify.annotations.Nullable;

/**
 * JPA entity for one catalogued book (table {@code books}), mapped by Hibernate ORM 7 (JPA 3.2,
 * Jakarta EE 11).
 *
 * <p>JSpecify on an entity: the package is {@code @NullMarked}, so the columns that may be
 * empty say so with {@code @Nullable}: the id (null until the first save) and the subtitle.
 * The no-arg constructor JPA needs leaves fields unset; that is the one place where the
 * annotations cannot be enforced, which is why it is {@code protected} and only for Hibernate.
 *
 * @author Animesh Kumar Dubey
 */
@Entity
@Table(name = "books")
public class Book {

    /** Database-generated key; {@code null} before the first save. */
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private @Nullable Long id;

    /** 13-digit ISBN, unique. */
    @Column(nullable = false, unique = true, length = 13)
    private String isbn = "";

    @Column(nullable = false)
    private String title = "";

    /** Optional subtitle (a nullable column). */
    private @Nullable String subtitle;

    /** One or more authors joined with " &amp; ". */
    @Column(nullable = false)
    private String author = "";

    @Column(name = "published_year", nullable = false)
    private int publishedYear;

    /** Stored by name ("SOFTWARE"), never by ordinal, so reordering the enum is safe. */
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Genre genre = Genre.FICTION;

    /** For Hibernate only. */
    protected Book() {
    }

    /**
     * @param isbn          13-digit ISBN
     * @param title         title
     * @param subtitle      optional subtitle
     * @param author        author(s)
     * @param publishedYear year of publication
     * @param genre         shelf
     */
    public Book(String isbn, String title, @Nullable String subtitle, String author, int publishedYear, Genre genre) {
        this.isbn = isbn;
        this.title = title;
        this.subtitle = subtitle;
        this.author = author;
        this.publishedYear = publishedYear;
        this.genre = genre;
    }

    /** @return id, {@code null} before the first save */
    public @Nullable Long getId() {
        return id;
    }

    /** @return the ISBN */
    public String getIsbn() {
        return isbn;
    }

    /** @return the title */
    public String getTitle() {
        return title;
    }

    /** @return the subtitle, or {@code null} */
    public @Nullable String getSubtitle() {
        return subtitle;
    }

    /** @return the author(s) */
    public String getAuthor() {
        return author;
    }

    /** @return year of publication */
    public int getPublishedYear() {
        return publishedYear;
    }

    /** @return the shelf */
    public Genre getGenre() {
        return genre;
    }
}
