package com.tutorials.springboot4.catalog;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

/**
 * Spring Data JPA repository: the interface is enough, Spring Data generates the queries from the
 * method names. Unchanged in style since Boot 2; under the hood it is Spring Data 2026.x with
 * Hibernate 7.
 *
 * @author Animesh Kumar Dubey
 */
public interface BookRepository extends JpaRepository<Book, Long> {

    /**
     * @param isbn a 13-digit ISBN
     * @return the book with that ISBN, if any
     */
    Optional<Book> findByIsbn(String isbn);

    /**
     * @param genre a shelf
     * @return its books, ordered by id
     */
    List<Book> findByGenreOrderById(Genre genre);

    /** @return every book ordered by id (stable output for clients and golden files) */
    List<Book> findAllByOrderById();
}
