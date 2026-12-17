package integration;

import com.tutorials.springboot2.SpringBoot2TutorialApplication;
import org.springframework.test.context.ContextConfiguration;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tutorials.springboot2.catalog.Book;
import com.tutorials.springboot2.catalog.BookRepository;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.autoconfigure.orm.jpa.TestEntityManager;
import org.springframework.dao.DataIntegrityViolationException;

/**
 * The {@code @DataJpaTest} slice: only JPA (entities, repositories, an embedded H2 database).
 *
 * <p>Each test runs in a transaction that is rolled back afterwards, so tests don't see each other's
 * rows. {@link TestEntityManager} inserts fixtures directly, bypassing the repository under test.
 * This proves that the derived query names and the JPQL really work against a database.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
@DataJpaTest
@ContextConfiguration(classes = SpringBoot2TutorialApplication.class)
class BookRepositoryDataJpaTest {

    @Autowired
    private TestEntityManager entityManager;

    @Autowired
    private BookRepository repository;

    @Test
    void derivedQueryIsCaseInsensitiveAndSortedByTitle() {
        entityManager.persist(new Book("9780000000002", "Zebra Patterns", "Ann Lee", 2001, 1));
        entityManager.persist(new Book("9780000000019", "Alpha Patterns", "ann lee", 2002, 1));
        entityManager.persist(new Book("9780000000026", "Other", "Bob Stone", 2003, 1));

        assertThat(repository.findByAuthorIgnoreCaseOrderByTitleAsc("ANN LEE"))
                .extracting(Book::getTitle).containsExactly("Alpha Patterns", "Zebra Patterns");
    }

    @Test
    void totalCopiesIsZeroForAnEmptyTable() {
        assertThat(repository.totalCopies()).isZero();
    }

    @Test
    void totalCopiesSumsEveryBook() {
        entityManager.persist(new Book("9780000000033", "A", "X", 2001, 2));
        entityManager.persist(new Book("9780000000040", "B", "Y", 2001, 5));

        assertThat(repository.totalCopies()).isEqualTo(7L);
    }

    @Test
    void isbnIsUniqueAtTheDatabaseLevel() {
        repository.saveAndFlush(new Book("9780000000057", "A", "X", 2001, 1));

        // The service checks duplicates first, but the unique constraint is the real guarantee.
        assertThatThrownBy(() -> repository.saveAndFlush(new Book("9780000000057", "B", "Y", 2002, 1)))
                .isInstanceOf(DataIntegrityViolationException.class);
    }
}
