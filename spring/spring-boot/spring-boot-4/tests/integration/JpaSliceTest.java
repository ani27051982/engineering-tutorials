package integration;

import static org.assertj.core.api.Assertions.assertThat;

import com.tutorials.springboot4.catalog.Book;
import com.tutorials.springboot4.catalog.BookRepository;
import com.tutorials.springboot4.catalog.Genre;

import com.tutorials.springboot4.SpringBoot4TutorialApplication;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;

/**
 * A {@code @DataJpaTest} slice on H2 with Hibernate 7. Each test runs in a transaction that is
 * rolled back. The seeder is an {@code ApplicationRunner}, which a slice does not load, so the
 * database starts empty here.
 *
 * <p>Boot 4 packages: {@code org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest} and
 * {@code org.springframework.boot.jpa.test.autoconfigure.TestEntityManager}.
 *
 * <p>{@code @ContextConfiguration} names the application class because the tests are not in its
 * package; the slice still filters which beans are created.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
@DataJpaTest
@ContextConfiguration(classes = SpringBoot4TutorialApplication.class)
class JpaSliceTest {

    @Autowired
    private TestEntityManager entityManager;

    @Autowired
    private BookRepository repository;

    /** Derived query by a unique column. */
    @Test
    void findByIsbn() {
        entityManager.persistAndFlush(new Book("9780141439518", "Pride and Prejudice", null, "Jane Austen", 1813, Genre.FICTION));
        assertThat(repository.findByIsbn("9780141439518")).get().extracting(Book::getTitle).isEqualTo("Pride and Prejudice");
        assertThat(repository.findByIsbn("0000000000000")).isEmpty();
    }

    /** Derived query with filter and ordering; the enum is stored as text. */
    @Test
    void findByGenreOrdersById() {
        entityManager.persist(new Book("9780000000001", "B", null, "X", 2001, Genre.HISTORY));
        entityManager.persist(new Book("9780000000002", "A", null, "Y", 2002, Genre.FICTION));
        entityManager.persist(new Book("9780000000003", "C", null, "Z", 2003, Genre.HISTORY));
        entityManager.flush();
        assertThat(repository.findByGenreOrderById(Genre.HISTORY)).extracting(Book::getTitle).containsExactly("B", "C");
    }

    /** Ids are generated on persist. */
    @Test
    void idsAreGenerated() {
        Book saved = repository.save(new Book("9780000000009", "T", null, "A", 1999, Genre.SOFTWARE));
        assertThat(saved.getId()).isNotNull();
    }
}
