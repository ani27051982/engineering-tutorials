package com.tutorials.springmvc6.catalog;

import java.util.List;
import java.util.Optional;

/**
 * Storage port for books: what {@link BookService} needs, without saying how books are stored.
 *
 * <p>Three implementations, chosen by Spring profile (see {@code database.StorageProfiles}):
 * <ul>
 *   <li>{@link BookRepository}: the in-memory map (default, profile {@code memory});</li>
 *   <li>{@code database.jdbc.JdbcBookRepository}: Spring JDBC (profile {@code jdbc});</li>
 *   <li>{@code database.jpa.JpaBookRepository}: JPA with Hibernate 6 (profile {@code jpa}).</li>
 * </ul>
 * The in-memory class keeps its original name {@code BookRepository} so existing code and tests
 * that create it with {@code new BookRepository()} still compile; the interface is new.
 *
 * @author Animesh Kumar Dubey
 */
public interface BookStore {

    /** @return every book ordered by id */
    List<Book> findAll();

    /**
     * @param id the book id
     * @return the book, or empty
     */
    Optional<Book> findById(long id);

    /**
     * @param isbn ISBN in any format (hyphens allowed)
     * @return the book with that ISBN, or empty
     */
    Optional<Book> findByIsbn(String isbn);

    /**
     * Inserts (no id) or replaces (with id).
     *
     * @param book the book
     * @return the stored book with its id
     */
    Book save(Book book);

    /**
     * @param id the id to remove
     * @return whether something was removed
     */
    boolean deleteById(long id);
}
