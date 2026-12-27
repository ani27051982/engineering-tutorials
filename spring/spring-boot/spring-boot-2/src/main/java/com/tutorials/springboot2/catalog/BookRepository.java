package com.tutorials.springboot2.catalog;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

/**
 * Spring Data JPA repository: we declare an interface, Spring Data generates the implementation.
 *
 * <p>{@link JpaRepository} already gives us {@code save}, {@code findById}, {@code findAll},
 * {@code deleteById}, paging and sorting. The extra methods below show the two ways of adding
 * queries:
 * <ul>
 *   <li><b>derived queries</b>: the method name is parsed ({@code findBy...IgnoreCase...OrderBy...})
 *       and turned into JPQL at startup, so a typo fails fast when the context starts;</li>
 *   <li><b>{@code @Query}</b>: explicit JPQL when the name would get too long or needs an aggregate.</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public interface BookRepository extends JpaRepository<Book, Long> {

    /**
     * Finds a book by its normalised ISBN.
     *
     * @param isbn normalised ISBN
     * @return the book, or empty when unknown
     */
    Optional<Book> findByIsbn(String isbn);

    /**
     * Derived query: {@code where lower(author) = lower(?1) order by title asc}.
     *
     * @param author author name, any case
     * @return that author's books sorted by title
     */
    List<Book> findByAuthorIgnoreCaseOrderByTitleAsc(String author);

    /**
     * Every book sorted by title, the order the API promises for {@code GET /api/books}.
     *
     * @return all books sorted by title
     */
    List<Book> findAllByOrderByTitleAsc();

    /**
     * JPQL aggregate: total number of copies over all books. {@code coalesce} makes an empty
     * table return 0 instead of {@code null}; the {@code cast} makes SQL Server add up BIGINTs, because
     * its SUM of an INT column is an INT that fails above 2147483647.
     *
     * @return total copies in the catalogue
     */
    @Query("select coalesce(sum(cast(b.copies as long)), 0) from Book b")
    long totalCopies();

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
