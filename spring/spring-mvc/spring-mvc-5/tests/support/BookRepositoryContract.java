package support;

import com.tutorials.springmvc5.catalog.Book;
import com.tutorials.springmvc5.catalog.BookRepository;
import com.tutorials.springmvc5.catalog.BookService;
import com.tutorials.springmvc5.catalog.DuplicateIsbnException;
import com.tutorials.springmvc5.database.Database;
import com.tutorials.springmvc5.database.RepositoryDemo;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The behaviour every {@link BookRepository} must have, whatever stores the books. Subclasses
 * name a profile (and a database); each test gets a freshly started root context, so each one
 * begins with the three seed books and ids 1, 2, 3.
 *
 * <p>One contract, three implementations: this is what makes swapping the in-memory map for
 * JDBC or JPA safe. The suite runs on H2 by default ({@code integration}) and on a real server
 * with {@code make test-db DB=...} ({@code database}).
 *
 * @author Animesh Kumar Dubey
 */
public abstract class BookRepositoryContract {

    /** The started root context (CatalogConfig with the profile). */
    protected AnnotationConfigApplicationContext context;

    /** The repository bean of that context (a transactional proxy for jdbc/jpa). */
    protected BookRepository repository;

    /** @return memory, jdbc or jpa */
    protected abstract String profile();

    /** @return the database for jdbc/jpa; H2 unless overridden */
    protected Database database() {
        return Database.H2;
    }

    @BeforeEach
    void startContext() {
        context = RepositoryDemo.start(profile(), database());
        repository = context.getBean(BookRepository.class);
    }

    @AfterEach
    void closeContext() {
        context.close();
    }

    @Test
    void startsWithTheThreeSeedBooksInIdOrder() {
        assertThat(repository.findAll()).extracting(Book::getId).containsExactly(1L, 2L, 3L);
        assertThat(repository.findAll()).extracting(Book::getTitle)
                .containsExactly("Effective Java", "Java Concurrency in Practice", "Spring in Action");
    }

    @Test
    void saveAssignsTheNextIdAndTheBookCanBeReadBack() {
        Book saved = repository.save(Book.unsaved("Design Patterns", "Erich Gamma", "9780201633610", 1994));
        assertThat(saved.getId()).isEqualTo(4L);
        assertThat(repository.findById(4)).contains(saved);
    }

    @Test
    void findByIdIsEmptyForAnUnknownId() {
        assertThat(repository.findById(99)).isEmpty();
    }

    @Test
    void findByIsbnAcceptsHyphenatedInput() {
        assertThat(repository.findByIsbn("978-0-321-34960-6")).map(Book::getTitle)
                .contains("Java Concurrency in Practice");
        assertThat(repository.findByIsbn("9780000000000")).isEmpty();
    }

    @Test
    void saveWithAnIdReplacesThatBook() {
        Book changed = new Book(2L, "JCIP", "Brian Goetz", "9780321349606", 2006);
        repository.save(changed);
        assertThat(repository.findById(2)).contains(changed);
        assertThat(repository.findAll()).hasSize(3);
    }

    @Test
    void deleteReportsWhetherABookWasRemoved() {
        assertThat(repository.deleteById(1)).isTrue();
        assertThat(repository.deleteById(1)).isFalse();
        assertThat(repository.findAll()).extracting(Book::getId).containsExactly(2L, 3L);
    }

    @Test
    void theServiceRejectsATakenIsbnWithItsOwnException() {
        BookService service = context.getBean(BookService.class);
        assertThatThrownBy(() -> service.create(Book.unsaved("Copy", "X", "978-0-13-468599-1", 2020)))
                .isInstanceOf(DuplicateIsbnException.class);
        assertThat(repository.findAll()).hasSize(3);
    }

    @Test
    void theServiceFiltersAndLimitsTheSameWayOnEveryStore() {
        BookService service = context.getBean(BookService.class);
        assertThat(service.list(Optional.of("goetz"), 20)).extracting(Book::getTitle)
                .containsExactly("Java Concurrency in Practice");
        assertThat(service.list(Optional.<String>empty(), 2)).extracting(Book::getId).containsExactly(1L, 2L);
    }
}
