package unit;

import com.tutorials.springmvc5.catalog.Book;
import com.tutorials.springmvc5.catalog.InMemoryBookRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Unit tests for the {@link Book} value object and the {@link InMemoryBookRepository}.
 * No Spring at all: these are plain Java classes.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class BookAndRepositoryTest {

    private InMemoryBookRepository repository;

    @BeforeEach
    void setUp() {
        repository = new InMemoryBookRepository();
        repository.saveAll(Arrays.asList(
                Book.unsaved("A", "Ann", "978-0-13-468599-1", 2018),
                Book.unsaved("B", "Bob", "9780321349606", 2006)));
    }

    @Test
    void isbnIsStoredWithoutHyphens() {
        // The canonical form makes "978-0-..." and "9780..." compare equal.
        assertThat(Book.unsaved("T", "A", "978-0-13-468599-1", 2018).getIsbn()).isEqualTo("9780134685991");
    }

    @Test
    void withIdReturnsACopyAndLeavesTheOriginalUnchanged() {
        Book unsaved = Book.unsaved("T", "A", "9780134685991", 2018);
        Book saved = unsaved.withId(7);
        assertThat(saved.getId()).isEqualTo(7L);
        assertThat(unsaved.getId()).isNull(); // immutability: the original is untouched
    }

    @Test
    void saveAssignsSequentialIds() {
        assertThat(repository.findAll()).extracting(Book::getId).containsExactly(1L, 2L);
        Book third = repository.save(Book.unsaved("C", "Cid", "9781617297571", 2022));
        assertThat(third.getId()).isEqualTo(3L);
    }

    @Test
    void findByIdReturnsEmptyOptionalForUnknownId() {
        assertThat(repository.findById(1)).isPresent();
        assertThat(repository.findById(99)).isEmpty();
    }

    @Test
    void findByIsbnAcceptsHyphenatedInput() {
        assertThat(repository.findByIsbn("978-0-321-34960-6")).map(Book::getTitle).contains("B");
    }

    @Test
    void deleteReportsWhetherSomethingWasRemoved() {
        assertThat(repository.deleteById(1)).isTrue();
        assertThat(repository.deleteById(1)).isFalse();
        assertThat(repository.findAll()).hasSize(1);
    }
}
