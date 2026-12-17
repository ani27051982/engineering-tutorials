package com.tutorials.springmvc5.catalog;

import java.util.List;
import java.util.Optional;

/**
 * Storage port for books: what the service needs, without saying how books are stored.
 *
 * <p>Returning {@link Optional} from a finder is the Java 8 way to say "may be absent" in the
 * type, instead of a {@code null} the caller can forget to check. Spring Data adopted the same
 * convention in its Java 8 generation (Spring Data 2.0, shipped with Spring 5).
 *
 * @author Animesh Kumar Dubey
 */
public interface BookRepository {

    /**
     * @return every book, ordered by id
     */
    List<Book> findAll();

    /**
     * @param id the book id
     * @return the book, or an empty Optional when no book has that id
     */
    Optional<Book> findById(long id);

    /**
     * @param isbn canonical ISBN-13
     * @return the book with that ISBN, if any
     */
    Optional<Book> findByIsbn(String isbn);

    /**
     * Inserts a new book (no id yet) or replaces an existing one (with id).
     *
     * @param book the book to store
     * @return the stored book, carrying its id
     */
    Book save(Book book);

    /**
     * @param id the id of the book to remove
     * @return {@code true} when a book was removed
     */
    boolean deleteById(long id);
}
