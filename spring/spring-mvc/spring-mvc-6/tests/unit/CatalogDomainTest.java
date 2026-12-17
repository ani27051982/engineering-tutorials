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
    void updateOfMissingBookIsNotFoundNotConflict() {
        assertThatThrownBy(() -> service.update(42, Book.unsaved("X", "Y", "9780134685991", 2000)))
                .isInstanceOf(BookNotFoundException.class);
    }

    @Test
    void listAppliesLimit() {
        assertThat(service.list(null, 2)).hasSize(2);
    }
}
