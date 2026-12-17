package support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.LocalDate;

import com.tutorials.springmvc7.catalog.Book;
import com.tutorials.springmvc7.catalog.BookService;
import com.tutorials.springmvc7.catalog.BookStore;
import com.tutorials.springmvc7.catalog.Genre;
import com.tutorials.springmvc7.catalog.InvalidBookException;
import com.tutorials.springmvc7.database.Database;
import com.tutorials.springmvc7.database.RepositoryDemo;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

/**
 * The behaviour every {@link BookStore} must have, whatever stores the books. Subclasses name a
 * profile (and a database); each test gets a freshly started root context, so each one begins
 * with the five seed books and ids 1 to 5.
 *
 * <p>One contract, three implementations: this is what makes swapping the in-memory map for
 * JDBC or JPA safe. The suite runs on H2 by default ({@code integration}) and on a real server
 * with {@code make test-db DB=...} ({@code database}).
 *
 * @author Animesh Kumar Dubey
 */
public abstract class BookRepositoryContract {

    /** A book the seed does not contain, with a subtitle; its id is ignored by {@code save}. */
    protected static final Book REFACTORING = new Book(42, "9780134757599", "Refactoring",
            "Improving the Design of Existing Code", "Martin Fowler", 2018, Genre.SOFTWARE, LocalDate.of(2026, 6, 15));

    /** The started root context (CatalogConfig with the profile). */
    protected AnnotationConfigApplicationContext context;

    /** The store bean of that context (a transactional proxy for jdbc/jpa). */
    protected BookStore repository;

    /** @return memory, jdbc or jpa */
    protected abstract String profile();

    /** @return the database for jdbc/jpa; H2 unless overridden */
    protected Database database() {
        return Database.H2;
    }

    @BeforeEach
    void startContext() {
        context = RepositoryDemo.start(profile(), database());
        repository = context.getBean(BookStore.class);
    }

    @AfterEach
    void closeContext() {
        context.close();
    }

    @Test
    void startsWithTheFiveSeedBooksInIdOrder() {
        assertThat(repository.findAll()).extracting(Book::id).containsExactly(1L, 2L, 3L, 4L, 5L);
        assertThat(repository.findAll()).extracting(Book::title).containsExactly("Effective Java", "Clean Code",
                "Design Patterns", "Pride and Prejudice", "To Kill a Mockingbird");
        assertThat(repository.count()).isEqualTo(5);
    }

    @Test
    void saveIgnoresTheGivenIdAssignsTheNextOneAndTheBookReadsBackEqual() {
        Book saved = repository.save(REFACTORING);
        assertThat(saved.id()).isEqualTo(6L);
        // Record equality: every component survived the round trip (subtitle, genre, LocalDate).
        assertThat(repository.findById(6)).contains(REFACTORING.withId(6));
        assertThat(repository.count()).isEqualTo(6);
    }

    @Test
    void aMissingSubtitleComesBackAsNullAndAPresentOneUnchanged() {
        assertThat(repository.findById(1)).get().extracting(Book::subtitle).isNull();
        assertThat(repository.findById(2)).get().extracting(Book::subtitle)
                .isEqualTo("A Handbook of Agile Software Craftsmanship");
    }

    @Test
    void genreAndAddedOnSurviveTheRoundTrip() {
        Book austen = repository.findById(4).orElseThrow();
        assertThat(austen.genre()).isEqualTo(Genre.FICTION);
        assertThat(austen.addedOn()).isEqualTo(LocalDate.of(2024, 4, 20));
        assertThat(austen.year()).isEqualTo(1813);
    }

    @Test
    void findByIdIsEmptyForAnUnknownId() {
        assertThat(repository.findById(99)).isEmpty();
    }

    @Test
    void findByIsbnFindsTheBookOrNothing() {
        assertThat(repository.findByIsbn("9780201633610")).map(Book::title).contains("Design Patterns");
        assertThat(repository.findByIsbn("9780000000000")).isEmpty();
    }

    @Test
    void theServiceRejectsATakenIsbnBeforeTheStoreIsTouched() {
        BookService service = context.getBean(BookService.class);
        assertThatThrownBy(() -> service.add("9780134685991", "Copy", null, "X", 2020, Genre.SOFTWARE))
                .isInstanceOf(InvalidBookException.class)
                .hasMessage("a book with isbn 9780134685991 already exists");
        assertThat(repository.count()).isEqualTo(5);
    }

    @Test
    void theServiceStampsNewBooksWithTheClockAndStoresABlankSubtitleAsNull() {
        BookService service = context.getBean(BookService.class);
        Book added = service.add("9780134757599", "Refactoring", "   ", "Martin Fowler", 2018, Genre.SOFTWARE);
        assertThat(added.id()).isEqualTo(6L);
        assertThat(repository.findById(6)).get().satisfies(book -> {
            assertThat(book.subtitle()).isNull();
            assertThat(book.addedOn()).isEqualTo(LocalDate.now(context.getBean(Clock.class)));
        });
    }

    @Test
    void theServiceFiltersAndLimitsTheSameWayOnEveryStore() {
        BookService service = context.getBean(BookService.class);
        assertThat(service.find(book -> book.genre() == Genre.FICTION, 1)).extracting(Book::id).containsExactly(4L);
        assertThat(service.find(book -> book.year() > 2000, 10)).extracting(Book::id).containsExactly(1L, 2L);
    }
}
