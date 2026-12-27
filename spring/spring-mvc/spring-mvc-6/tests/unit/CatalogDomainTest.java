package unit;

import com.tutorials.springmvc6.catalog.Book;
import com.tutorials.springmvc6.catalog.BookNotFoundException;
import com.tutorials.springmvc6.catalog.BookRepository;
import com.tutorials.springmvc6.catalog.BookService;
import com.tutorials.springmvc6.catalog.BookService.SortOrder;
import com.tutorials.springmvc6.catalog.CatalogConfig;
import com.tutorials.springmvc6.catalog.DuplicateIsbnException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Unit tests for the record-based domain: {@link Book}, {@link BookRepository} and
 * {@link BookService}, with the real repository (it is in-memory and fast, so no mock needed).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class CatalogDomainTest {

    private BookService service;

    @BeforeEach
    void setUp() {
        BookRepository repository = new BookRepository();
        CatalogConfig.SEED.forEach(repository::save);
        service = new BookService(repository);
    }

    @Test
    void recordCompactConstructorNormalisesTheIsbn() {
        assertThat(Book.unsaved("T", "A", "978-0-13-468599-1", 2018).isbn()).isEqualTo("9780134685991");
    }

    @Test
    void recordsAreEqualWhenTheirComponentsAre() {
        // equals/hashCode are generated from all components.
        assertThat(new Book(1L, "T", "A", "9780134685991", 2018)).isEqualTo(new Book(1L, "T", "A", "978-0134685991", 2018));
    }

    @Test
    void recordConstructorRejectsMissingTitle() {
        assertThatThrownBy(() -> Book.unsaved(null, "A", "9780134685991", 2018))
                .isInstanceOf(NullPointerException.class).hasMessage("title");
    }

    @Test
    void searchCombinesAuthorAndYearRange() {
        assertThat(service.search(null, 2010, 2020, SortOrder.ID)).extracting(Book::title).containsExactly("Effective Java");
        assertThat(service.search("GOETZ", null, null, SortOrder.ID)).extracting(Book::id).containsExactly(2L);
    }

    @Test
    void switchExpressionSortOrders() {
        assertThat(service.search(null, null, null, SortOrder.YEAR)).extracting(Book::year).containsExactly(2006, 2018, 2022);
        assertThat(service.search(null, null, null, SortOrder.TITLE)).extracting(Book::title)
                .containsExactly("Effective Java", "Java Concurrency in Practice", "Spring in Action");
    }

    @Test
    void createRejectsDuplicateIsbn() {
        assertThatThrownBy(() -> service.create(Book.unsaved("X", "Y", "9780134685991", 2000)))
                .isInstanceOf(DuplicateIsbnException.class);
    }

    @Test
    void twoRequestsForTheSameIsbnAtOnceStoreOneBook() throws Exception {
        // findByIsbn holds each caller until both are inside it, or half a second has passed: if the
        // check and the save are separate steps, both see "no such ISBN" and both save.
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
        BookService shared = new BookService(store);
        ExecutorService requests = Executors.newFixedThreadPool(2);
        try {
            Callable<Book> create = () -> shared.create(Book.unsaved("T", "A", "9780132350884", 2008));
            int refused = 0;
            for (Future<Book> request : requests.invokeAll(List.of(create, create))) {
                try {
                    request.get();
                } catch (ExecutionException e) {
                    assertThat(e).hasCauseInstanceOf(DuplicateIsbnException.class);
                    refused++;
                }
            }
            assertThat(refused).isEqualTo(1);
            assertThat(store.findAll()).hasSize(1);
        } finally {
            requests.shutdownNow();
        }
    }

    @Test
    void updateOfMissingBookIsNotFoundNotConflict() {
        assertThatThrownBy(() -> service.update(42, Book.unsaved("X", "Y", "9780134685991", 2000)))
                .isInstanceOf(BookNotFoundException.class);
    }

    @Test
    void listAppliesLimit() {
        assertThat(service.list(null, 2)).hasSize(2);
    }
}
