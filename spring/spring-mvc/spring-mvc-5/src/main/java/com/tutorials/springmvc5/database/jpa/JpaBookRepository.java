package com.tutorials.springmvc5.database.jpa;

import com.tutorials.springmvc5.catalog.Book;
import com.tutorials.springmvc5.catalog.BookNotFoundException;
import com.tutorials.springmvc5.catalog.BookRepository;
import com.tutorials.springmvc5.database.Database;
import com.tutorials.springmvc5.database.RepositoryDemo;
import com.tutorials.springmvc5.database.StorageProfiles;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import javax.persistence.EntityManager;
import javax.persistence.PersistenceContext;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * {@link BookRepository} on JPA with Hibernate: you describe the mapping ({@link BookEntity}),
 * Hibernate writes the SQL.
 *
 * <p>The same five operations as {@code jdbc.JdbcBookRepository}, side by side:
 * <ul>
 *   <li>queries are JPQL, written against the ENTITY ({@code BookEntity b}, {@code b.year}),
 *       not the table, and Hibernate translates them into each database's SQL;</li>
 *   <li>{@code persist} inserts, {@code find} loads by id, {@code remove} deletes;</li>
 *   <li>an update is just changing a managed entity inside a transaction.</li>
 * </ul>
 *
 * <p>{@code @Repository} matters here: together with the
 * {@code PersistenceExceptionTranslationPostProcessor} in {@link JpaConfig} it translates
 * Hibernate's exceptions into Spring's {@code DataAccessException}s, so callers catch the same
 * {@code DataIntegrityViolationException} whichever repository is active.
 *
 * @author Animesh Kumar Dubey
 */
@Repository
@Transactional(readOnly = true)
public class JpaBookRepository implements BookRepository {

    /**
     * Not a real EntityManager: a thread-safe proxy that Spring injects and that delegates to the
     * EntityManager of the CURRENT transaction. That is why it can be a field of a singleton.
     * (An EntityManager itself is not thread-safe.)
     */
    @PersistenceContext
    private EntityManager entityManager;

    @Override
    public List<Book> findAll() {
        // Entities are converted to Book INSIDE the transaction: nothing lazy escapes it.
        return entityManager.createQuery("SELECT b FROM BookEntity b ORDER BY b.id", BookEntity.class)
                .getResultList().stream().map(BookEntity::toBook).collect(Collectors.toList());
    }

    @Override
    public Optional<Book> findById(long id) {
        // find() returns null for a missing row (getReference() would throw later instead).
        return Optional.ofNullable(entityManager.find(BookEntity.class, id)).map(BookEntity::toBook);
    }

    @Override
    public Optional<Book> findByIsbn(String isbn) {
        // getResultStream (JPA 2.2) + findFirst; getSingleResult would throw NoResultException.
        return entityManager.createQuery("SELECT b FROM BookEntity b WHERE b.isbn = :isbn", BookEntity.class)
                .setParameter("isbn", Book.canonicalIsbn(isbn))
                .getResultStream().findFirst().map(BookEntity::toBook);
    }

    @Override
    @Transactional
    public Book save(Book book) {
        if (book.getId() == null) {
            BookEntity entity = BookEntity.from(book);
            // With IDENTITY, persist() runs the INSERT at once, so the id is known right here.
            entityManager.persist(entity);
            return entity.toBook();
        }
        BookEntity managed = entityManager.find(BookEntity.class, book.getId());
        if (managed == null) {
            throw new BookNotFoundException(book.getId());
        }
        // No UPDATE statement and no merge(): Hibernate compares the managed entity with the
        // snapshot it loaded and flushes the difference when the transaction commits.
        managed.copyFrom(book);
        return managed.toBook();
    }

    @Override
    @Transactional
    public boolean deleteById(long id) {
        BookEntity managed = entityManager.find(BookEntity.class, id);
        if (managed == null) {
            return false;
        }
        entityManager.remove(managed);
        return true;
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
