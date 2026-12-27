package unit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import com.tutorials.springmvc7.catalog.Book;
import com.tutorials.springmvc7.catalog.BookNotFoundException;
import com.tutorials.springmvc7.catalog.BookRepository;
import com.tutorials.springmvc7.catalog.BookService;
import com.tutorials.springmvc7.catalog.CatalogConfig;
import com.tutorials.springmvc7.catalog.Genre;
import com.tutorials.springmvc7.catalog.InvalidBookException;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests of {@link BookService} and {@link BookRepository}: plain Java, no Spring at all.
 *
 * <p>The clock is fixed so the {@code addedOn} date of new books is predictable.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class BookServiceTest {

    /** 15 June 2026, midnight UTC: "today" for every book added in these tests. */
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-06-15T00:00:00Z"), ZoneOffset.UTC);

    private BookService service;

    @BeforeEach
    void setUp() {
        // A fresh repository with the five demo books for every test: no shared state.
        BookRepository repository = new BookRepository();
        CatalogConfig.seed(repository);
        service = new BookService(repository, CLOCK);
    }

    /** Seeded ids start at 1 and follow the seed order. */
    @Test
    void getReturnsSeededBookById() {
        assertThat(service.get(1).title()).isEqualTo("Effective Java");
        assertThat(service.all()).extracting(Book::id).containsExactly(1L, 2L, 3L, 4L, 5L);
    }

    /** Unknown ids become a domain exception (mapped to 404 by the web layer). */
    @Test
    void unknownIdThrowsBookNotFound() {
        assertThatThrownBy(() -> service.get(99))
                .isInstanceOf(BookNotFoundException.class)
                .hasMessage("Book 99 does not exist");
    }

    /** A valid book gets the next id, today's date and a stripped title. */
    @Test
    void addStoresBookWithClockDateAndNextId() {
        Book added = service.add("9781617294945", "  Spring in Action ", null, "Craig Walls", 2022, Genre.SOFTWARE);

        assertThat(added.id()).isEqualTo(6);
        assertThat(added.title()).isEqualTo("Spring in Action");
        assertThat(added.addedOn()).isEqualTo(LocalDate.of(2026, 6, 15));
        assertThat(service.count()).isEqualTo(6);
    }

    /** "" and blanks are normalised to null: one way to say "no subtitle". */
    @Test
    void blankSubtitleBecomesNull() {
        Book added = service.add("9781617294945", "Spring in Action", "   ", "Craig Walls", 2022, Genre.SOFTWARE);
        assertThat(added.subtitle()).isNull();
    }

    /** Each business rule produces its own precise message. */
    @Test
    void rulesAreCheckedWithPreciseMessages() {
        assertThatThrownBy(() -> service.add("123", "T", null, "A", 2020, Genre.FICTION))
                .isInstanceOf(InvalidBookException.class).hasMessage("isbn must be exactly 13 digits");
        assertThatThrownBy(() -> service.add("9781617294945", " ", null, "A", 2020, Genre.FICTION))
                .hasMessage("title must not be blank");
        assertThatThrownBy(() -> service.add("9781617294945", "T", null, "A", 2028, Genre.FICTION))
                .hasMessage("year must be between 1450 and 2027");
    }

    /** ISBNs are unique across the catalogue. */
    @Test
    void duplicateIsbnIsRejected() {
        assertThatThrownBy(() -> service.add("9780134685991", "Copy", null, "Someone", 2020, Genre.SOFTWARE))
                .isInstanceOf(InvalidBookException.class)
                .hasMessageContaining("already exists");
    }

    /** The database columns hold 255 characters; a longer text must be a 400, not a failed INSERT. */
    @Test
    void textLongerThanItsColumnIsRejected() {
        String fits = "x".repeat(255);
        String tooLong = "x".repeat(256);
        assertThat(service.add("9781617294945", fits, fits, fits, 2020, Genre.FICTION).title()).hasSize(255);
        assertThatThrownBy(() -> service.add("9781617294952", tooLong, null, "A", 2020, Genre.FICTION))
                .isInstanceOf(InvalidBookException.class).hasMessage("title must be at most 255 characters");
        assertThatThrownBy(() -> service.add("9781617294952", "T", tooLong, "A", 2020, Genre.FICTION))
                .isInstanceOf(InvalidBookException.class).hasMessage("subtitle must be at most 255 characters");
        assertThatThrownBy(() -> service.add("9781617294952", "T", null, tooLong, 2020, Genre.FICTION))
                .isInstanceOf(InvalidBookException.class).hasMessage("author must be at most 255 characters");
    }

    /** JSON may contain "\\u0000", PostgreSQL text may not: the INSERT would fail. */
    @Test
    void theNulCharacterIsRejected() {
        assertThatThrownBy(() -> service.add("9781617294952", "a\0b", null, "A", 2020, Genre.FICTION))
                .isInstanceOf(InvalidBookException.class).hasMessage("title must not contain the NUL character");
        assertThatThrownBy(() -> service.add("9781617294952", "T", "a\0b", "A", 2020, Genre.FICTION))
                .isInstanceOf(InvalidBookException.class).hasMessage("subtitle must not contain the NUL character");
    }

    /**
     * Two requests with the same new ISBN at the same moment. findByIsbn holds each caller until
     * both are inside it, or half a second has passed: if the check and the save are separate
     * steps, both see "no such ISBN" and both save.
     */
    @Test
    void twoRequestsForTheSameIsbnAtOnceStoreOneBook() throws Exception {
        CountDownLatch bothInside = new CountDownLatch(2);
        BookRepository store = new BookRepository() {
            @Override
            public Optional<Book> findByIsbn(String isbn) {
                Optional<Book> found = super.findByIsbn(isbn);
                bothInside.countDown();
                try {
                    bothInside.await(500, TimeUnit.MILLISECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return found;
            }
        };
        BookService shared = new BookService(store, CLOCK);
        try (ExecutorService requests = Executors.newFixedThreadPool(2)) {
            Callable<Book> add = () -> shared.add("9781617294945", "T", null, "A", 2020, Genre.FICTION);
            int refused = 0;
            for (Future<Book> request : requests.invokeAll(List.of(add, add))) {
                try {
                    request.get();
                } catch (ExecutionException e) {
                    assertThat(e).hasCauseInstanceOf(InvalidBookException.class);
                    refused++;
                }
            }
            assertThat(refused).isEqualTo(1);
            assertThat(store.count()).isEqualTo(1);
        }
    }

    /** The record refuses null for non-null components even though Java would allow it. */
    @Test
    void recordRejectsNullForNonNullComponents() {
        assertThatThrownBy(() -> new Book(1, "9780134685991", null, null, "A", 2000, Genre.FICTION, LocalDate.now()))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("title");
    }
}
