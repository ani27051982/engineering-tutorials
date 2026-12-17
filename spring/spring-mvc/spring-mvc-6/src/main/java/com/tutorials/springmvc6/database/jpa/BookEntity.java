package com.tutorials.springmvc6.database.jpa;

import com.tutorials.springmvc6.catalog.Book;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * The JPA mapping of a book: one instance per row of {@code books}.
 *
 * <p>Why a second class next to {@link Book}? JPA needs things an immutable value object does
 * not have: a no-argument constructor, non-final fields Hibernate can set by reflection, and a
 * mutable state it can compare at commit time to write UPDATEs by itself ("dirty checking").
 * Keeping the entity inside the persistence package means the rest of the application keeps
 * working with the immutable {@link Book}; {@link #from(Book)} and {@link #toBook()} convert.
 *
 * <p>{@code jakarta.persistence}: Spring 5 and Hibernate 5.6 still use the Java EE namespace.
 * Hibernate 6 / Spring 6 moved to {@code jakarta.persistence} (see spring-mvc-6).
 *
 * @author Animesh Kumar Dubey
 */
@Entity
@Table(name = "books")
public class BookEntity {

    /**
     * IDENTITY: the database generates the id on INSERT, exactly like the JDBC schema. Simple and
     * portable across all five databases; the cost is that Hibernate must INSERT immediately on
     * {@code persist} to learn the id, so it cannot batch inserts (SEQUENCE can).
     */
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** {@code unique = true} makes Hibernate's generated DDL add the same UNIQUE constraint. */
    @Column(nullable = false, unique = true, length = 13)
    private String isbn;

    @Column(nullable = false)
    private String title;

    @Column(nullable = false)
    private String author;

    /** The field is {@code year}, the column {@code published_year} (YEAR is reserved in H2 2.x). */
    @Column(name = "published_year", nullable = false)
    private int year;

    /** For JPA only: Hibernate instantiates entities through it. */
    protected BookEntity() {
    }

    /**
     * @param book the value to store; its id is ignored (the database assigns one)
     * @return a new, not yet persistent entity
     */
    static BookEntity from(Book book) {
        BookEntity entity = new BookEntity();
        entity.copyFrom(book);
        return entity;
    }

    /**
     * Overwrites every column except the id. Called on a MANAGED entity this is the whole
     * "update": no SQL and no save call, Hibernate notices the change and flushes an UPDATE.
     *
     * @param book the new values
     */
    void copyFrom(Book book) {
        this.isbn = book.isbn();
        this.title = book.title();
        this.author = book.author();
        this.year = book.year();
    }

    /** @return an immutable snapshot for the rest of the application */
    Book toBook() {
        return new Book(id, title, author, isbn, year);
    }

    /** @return the generated id, {@code null} before the entity is persisted */
    public Long getId() {
        return id;
    }
}
