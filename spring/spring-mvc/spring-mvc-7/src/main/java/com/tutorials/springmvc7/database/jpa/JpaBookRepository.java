package com.tutorials.springmvc7.database.jpa;

import java.util.List;
import java.util.Optional;

import com.tutorials.springmvc7.catalog.Book;
import com.tutorials.springmvc7.catalog.BookStore;
import com.tutorials.springmvc7.database.Database;
import com.tutorials.springmvc7.database.RepositoryDemo;
import com.tutorials.springmvc7.database.StorageProfiles;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;

import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * {@link BookStore} on JPA with Hibernate 7: you describe the mapping ({@link BookEntity}),
 * Hibernate writes the SQL.
 *
 * <p>The same operations as {@code jdbc.JdbcBookRepository}, side by side:
 * <ul>
 *   <li>queries are JPQL, written against the ENTITY ({@code BookEntity b}), not the table, and
 *       Hibernate translates them into each database's SQL;</li>
 *   <li>{@code persist} inserts, {@code find} loads by id;</li>
 *   <li>no RowMapper: Hibernate builds entities from rows, {@link BookEntity#toBook()} turns
 *       them into records.</li>
 * </ul>
 *
 * <p>{@code @Repository} matters here: with the {@code PersistenceExceptionTranslationPostProcessor}
 * in {@link JpaConfig} it translates Hibernate's exceptions into Spring's
 * {@code DataAccessException}s, so callers catch the same {@code DataIntegrityViolationException}
 * whichever store is active.
 *
 * @author Animesh Kumar Dubey
 */
@Repository
@Transactional(readOnly = true)
public class JpaBookRepository implements BookStore {

    /**
     * Not a real EntityManager: a thread-safe proxy that Spring injects and that delegates to the
     * EntityManager of the CURRENT transaction, which is why it can be a field of a singleton.
     * Field injection is the norm here: {@code @PersistenceContext} is not a constructor annotation.
     */
    @PersistenceContext
    @SuppressWarnings("NullAway.Init") // set by Spring right after construction
    private EntityManager entityManager;

    @Override
    @Transactional
    public Book save(Book book) {
        BookEntity entity = BookEntity.from(book);
        // With IDENTITY, persist() runs the INSERT at once, so the id is known right here.
        entityManager.persist(entity);
        return entity.toBook();
    }

    @Override
    public Optional<Book> findById(long id) {
        // find() returns null for a missing row (getReference() would throw later instead).
        return Optional.ofNullable(entityManager.find(BookEntity.class, id)).map(BookEntity::toBook);
    }

    @Override
    public Optional<Book> findByIsbn(String isbn) {
        // getResultStream + findFirst; getSingleResult would throw NoResultException.
        return entityManager.createQuery("SELECT b FROM BookEntity b WHERE b.isbn = :isbn", BookEntity.class)
                .setParameter("isbn", isbn)
                .getResultStream().findFirst().map(BookEntity::toBook);
    }

    @Override
    public List<Book> findAll() {
        // Entities are converted to records INSIDE the transaction: nothing lazy escapes it.
        return entityManager.createQuery("SELECT b FROM BookEntity b ORDER BY b.id", BookEntity.class)
                .getResultList().stream().map(BookEntity::toBook).toList();
    }

    @Override
    public int count() {
        // JPQL count() is always a Long, on every database.
        return Math.toIntExact(entityManager.createQuery("SELECT COUNT(b) FROM BookEntity b", Long.class)
                .getSingleResult());
    }

    /**
     * Runs the repository demo with profile {@code jpa} on the database chosen with {@code DB}
     * (H2 when unset), for example {@code DB=oracle}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        RepositoryDemo.run(System.out, StorageProfiles.JPA, Database.selected());
    }
}
