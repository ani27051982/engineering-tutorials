package unit;

import static io.micrometer.observation.tck.TestObservationRegistryAssert.assertThat;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.tutorials.springboot3.catalog.Book;
import com.tutorials.springboot3.catalog.BookNotFoundException;
import com.tutorials.springboot3.catalog.BookRepository;
import com.tutorials.springboot3.catalog.BookResponse;
import com.tutorials.springboot3.catalog.BookService;
import com.tutorials.springboot3.catalog.InvalidBookException;
import com.tutorials.springboot3.observability.CatalogObservations;
import io.micrometer.observation.tck.TestObservationRegistry;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import support.SampleBooks;

/**
 * Unit tests of {@link BookService}: Mockito for the repository and Micrometer's
 * {@link TestObservationRegistry}, which records observations in memory so we can assert on them.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
@ExtendWith(MockitoExtension.class)
class BookServiceTest {

    @Mock
    private BookRepository repository;

    private final TestObservationRegistry observations = TestObservationRegistry.create();
    private BookService service;

    @BeforeEach
    void setUp() {
        service = new BookService(repository, new CatalogObservations(observations));
    }

    @Test
    void successfulLookupIsObservedWithOutcomeFound() {
        when(repository.findById(1L)).thenReturn(Optional.of(new Book("9780134757599", "Refactoring", "Martin Fowler", 2018, 2)));

        assertThat(service.get(1L).title()).isEqualTo("Refactoring");

        assertThat(observations)
                .hasObservationWithNameEqualTo(CatalogObservations.LOOKUP)
                .that()
                .hasLowCardinalityKeyValue("outcome", "found")
                .hasHighCardinalityKeyValue("book.id", "1")
                .hasBeenStarted()
                .hasBeenStopped();
    }

    @Test
    void missingBookIsObservedAndBecomesA404Problem() {
        when(repository.findById(2L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.get(2L))
                .isInstanceOfSatisfying(BookNotFoundException.class, ex -> {
                    assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
                    assertThat(ex.getBody().getProperties()).containsEntry("bookId", 2L);
                });
        assertThat(observations).hasObservationWithNameEqualTo(CatalogObservations.LOOKUP)
                .that().hasLowCardinalityKeyValue("outcome", "missing");
    }

    @Test
    void createRejectsWrongCheckDigitWith400() {
        assertThatThrownBy(() -> service.create(SampleBooks.book("978-0-13-475759-0", "T", "A")))
                .isInstanceOfSatisfying(InvalidBookException.class,
                        ex -> assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));
        verify(repository, never()).save(any());
    }

    @Test
    void createRejectsDuplicateWith409() {
        when(repository.findByIsbn("9780134757599")).thenReturn(Optional.of(new Book("9780134757599", "R", "M", 2018, 1)));

        assertThatThrownBy(() -> service.create(SampleBooks.refactoring()))
                .isInstanceOfSatisfying(InvalidBookException.class,
                        ex -> assertThat(ex.getBody().getTitle()).isEqualTo("Duplicate ISBN"));
    }

    @Test
    void createNeverStoresAnEmptyTitle() {
        // @NotBlank tests trim(), which keeps an em space; strip() would remove it and leave "".
        when(repository.findByIsbn("9780134757599")).thenReturn(Optional.empty());
        when(repository.save(any(Book.class))).thenAnswer(invocation -> invocation.getArgument(0));

        assertThat(service.create(SampleBooks.book(SampleBooks.REFACTORING_ISBN, "\u2003", "A")).title()).isNotEmpty();
    }

    @Test
    void createReportsADuplicateThatAnotherRequestInsertedMeanwhile() {
        // The check saw nothing, then the unique constraint refused the INSERT.
        when(repository.findByIsbn("9780134757599")).thenReturn(Optional.empty());
        when(repository.save(any(Book.class))).thenThrow(new DataIntegrityViolationException("unique constraint"));

        assertThatThrownBy(() -> service.create(SampleBooks.refactoring()))
                .isInstanceOfSatisfying(InvalidBookException.class,
                        ex -> assertThat(ex.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
    }

    @Test
    void failedLookupKeepsTheOutcomeTag() {
        // Prometheus needs the same tag names on every sample of a metric, failures included.
        when(repository.findById(3L)).thenThrow(new IllegalStateException("database is gone"));

        assertThatThrownBy(() -> service.get(3L)).isInstanceOf(IllegalStateException.class);
        assertThat(observations).hasObservationWithNameEqualTo(CatalogObservations.LOOKUP)
                .that().hasLowCardinalityKeyValue("outcome", "failed").hasError();
    }

    @Test
    void createNormalisesAndStrips() {
        when(repository.findByIsbn("9780134757599")).thenReturn(Optional.empty());
        when(repository.save(any(Book.class))).thenAnswer(invocation -> invocation.getArgument(0));

        BookResponse saved = service.create(new com.tutorials.springboot3.catalog.BookRequest(
                SampleBooks.REFACTORING_ISBN, "  Refactoring ", " Martin Fowler", 2018, 2));

        assertThat(saved.isbn()).isEqualTo("9780134757599");
        assertThat(saved.title()).isEqualTo("Refactoring");
        assertThat(saved.author()).isEqualTo("Martin Fowler");
    }
}
