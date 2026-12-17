package com.tutorials.springboot3.catalog;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

/**
 * Spring Data JPA repository; the implementation is generated at startup (or at build time with AOT).
 *
 * @author Animesh Kumar Dubey
 */
public interface BookRepository extends JpaRepository<Book, Long> {

    /**
     * @param isbn normalised ISBN
     * @return the book with that ISBN, if any
     */
    Optional<Book> findByIsbn(String isbn);

    /** @return every book sorted by title */
    List<Book> findAllByOrderByTitleAsc();

    /**
     * @param author author name in any case
     * @return the author's books sorted by title
     */
    List<Book> findByAuthorIgnoreCaseOrderByTitleAsc(String author);
}
