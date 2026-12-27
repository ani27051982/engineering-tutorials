package com.tutorials.springboot3.catalog;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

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

    /**
     * Deletes with one statement. The row count tells whether the book was still there, which
     * {@code deleteById} does not.
     *
     * @param id book id
     * @return 1 when the book was deleted, 0 when there was none
     */
    @Modifying
    @Query("delete from Book b where b.id = ?1")
    int deleteOneById(long id);
}
