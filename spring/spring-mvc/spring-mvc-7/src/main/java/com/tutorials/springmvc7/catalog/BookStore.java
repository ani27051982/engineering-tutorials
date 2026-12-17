package com.tutorials.springmvc7.catalog;

import java.util.List;
import java.util.Optional;

/**
 * Storage port for books: what {@link BookService} needs, without saying how books are stored.
 *
 * <p>Three implementations, chosen by Spring profile (see {@code database.StorageProfiles}):
 * <ul>
 *   <li>{@link BookRepository}: the in-memory map (default, profile {@code memory});</li>
 *   <li>{@code database.jdbc.JdbcBookRepository}: Spring JDBC (profile {@code jdbc});</li>
 *   <li>{@code database.jpa.JpaBookRepository}: JPA with Hibernate 7 (profile {@code jpa}).</li>
 * </ul>
 * The in-memory class keeps its original name {@code BookRepository} so existing code and tests
 * that create it with {@code new BookRepository()} still compile; the interface is new.
 *
 * @author Animesh Kumar Dubey
 */
public interface BookStore {

    /**
     * Stores a new book and assigns it the next id.
     *
     * @param book the book to store; its own id is ignored
     * @return the stored copy, carrying its new id
     */
    Book save(Book book);

    /**
     * @param id catalogue id
     * @return the book, or {@link Optional#empty()}
     */
    Optional<Book> findById(long id);

    /**
     * @param isbn a 13-digit ISBN
     * @return the book with that ISBN, if any
     */
    Optional<Book> findByIsbn(String isbn);

    /** @return every book, ordered by id */
    List<Book> findAll();

    /** @return number of stored books */
    int count();
}
