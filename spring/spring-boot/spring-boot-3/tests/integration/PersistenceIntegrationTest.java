package integration;

import static org.assertj.core.api.Assertions.assertThat;

import com.tutorials.springboot3.SpringBoot3TutorialApplication;
import com.tutorials.springboot3.catalog.Book;
import com.tutorials.springboot3.catalog.BookRepository;
import com.tutorials.springboot3.jdbcclient.AuthorStats;
import com.tutorials.springboot3.jdbcclient.CatalogReportRepository;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.autoconfigure.orm.jpa.TestEntityManager;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ContextConfiguration;

/**
 * JPA (Hibernate 6.6) and {@code JdbcClient} against the same H2 database in one {@code @DataJpaTest}.
 * The slice auto-configures {@code JdbcClient} too; {@code @Import} adds our SQL repository, which
 * the slice would not scan on its own.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
@DataJpaTest
@ContextConfiguration(classes = SpringBoot3TutorialApplication.class)
@Import(CatalogReportRepository.class)
class PersistenceIntegrationTest {

    @Autowired
    private TestEntityManager entityManager;

    @Autowired
    private BookRepository books;

    @Autowired
    private CatalogReportRepository reports;

    @Test
    void derivedQuerySortsByTitle() {
        entityManager.persist(new Book("9790000000001", "Zed", "Ann", 2001, 1));
        entityManager.persist(new Book("9790000000002", "Abe", "ann", 2001, 1));

        assertThat(books.findByAuthorIgnoreCaseOrderByTitleAsc("ANN")).extracting(Book::getTitle).containsExactly("Abe", "Zed");
    }

    @Test
    void jdbcClientMapsColumnsOntoTheRecord() {
        entityManager.persist(new Book("9790000000003", "One", "Kim", 2001, 2));
        entityManager.persist(new Book("9790000000004", "Two", "Kim", 2002, 3));
        entityManager.persist(new Book("9790000000005", "Solo", "Lee", 2003, 9));
        entityManager.flush(); // JdbcClient bypasses Hibernate, so pending inserts must reach the database first

        assertThat(reports.byAuthor(1)).containsExactly(new AuthorStats("Lee", 1, 9), new AuthorStats("Kim", 2, 5));
        assertThat(reports.byAuthor(2)).containsExactly(new AuthorStats("Kim", 2, 5));
    }
}
