package unit;

import com.tutorials.springmvc5.catalog.Book;
import com.tutorials.springmvc5.catalog.BookNotFoundException;
import com.tutorials.springmvc5.catalog.BookRepository;
import com.tutorials.springmvc5.catalog.BookService;
import com.tutorials.springmvc5.catalog.DuplicateIsbnException;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Arrays;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Unit tests for {@link BookService} with a Mockito mock in place of the repository, so each
 * test controls exactly what "the database" returns.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
@ExtendWith(MockitoExtension.class)
class BookServiceTest {

    @Mock
    private BookRepository repository;

    // Mockito builds the service with the mock passed to its constructor.
    @InjectMocks
    private BookService service;

    private final Book effectiveJava = new Book(1L, "Effective Java", "Joshua Bloch", "9780134685991", 2018);
    private final Book jcip = new Book(2L, "Java Concurrency in Practice", "Brian Goetz", "9780321349606", 2006);

    @Test
    void listFiltersByAuthorIgnoringCase() {
        when(repository.findAll()).thenReturn(Arrays.asList(effectiveJava, jcip));
        assertThat(service.list(Optional.of("GOETZ"), 20)).containsExactly(jcip);
    }

    @Test
    void listAppliesTheLimit() {
        when(repository.findAll()).thenReturn(Arrays.asList(effectiveJava, jcip));
        assertThat(service.list(Optional.empty(), 1)).containsExactly(effectiveJava);
    }

    @Test
    void getThrowsNotFoundForUnknownId() {
        when(repository.findById(42)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.get(42))
                .isInstanceOf(BookNotFoundException.class)
                .hasMessage("No book with id 42");
    }

    @Test
    void createRejectsADuplicateIsbnWithoutSaving() {
        when(repository.findByIsbn("9780134685991")).thenReturn(Optional.of(effectiveJava));
        Book copy = Book.unsaved("Copy", "Someone", "978-0-13-468599-1", 2020);
        assertThatThrownBy(() -> service.create(copy)).isInstanceOf(DuplicateIsbnException.class);
        verify(repository, never()).save(any());
    }

    @Test
    void updateKeepsTheIdAndAllowsTheBooksOwnIsbn() {
        when(repository.findById(1)).thenReturn(Optional.of(effectiveJava));
        when(repository.findByIsbn("9780134685991")).thenReturn(Optional.of(effectiveJava));
        when(repository.save(any())).thenAnswer(call -> call.getArgument(0));
        Book changed = service.update(1, Book.unsaved("Effective Java 3e", "Joshua Bloch", "9780134685991", 2018));
        assertThat(changed.getId()).isEqualTo(1L);
        assertThat(changed.getTitle()).isEqualTo("Effective Java 3e");
    }

    @Test
    void deleteOfUnknownIdThrows() {
        when(repository.deleteById(9)).thenReturn(false);
        assertThatThrownBy(() -> service.delete(9)).isInstanceOf(BookNotFoundException.class);
    }

    @Test
    void authorCountCountsDistinctAuthors() {
        Book secondBloch = new Book(3L, "Java Puzzlers", "Joshua Bloch", "9780321336781", 2005);
        when(repository.findAll()).thenReturn(Arrays.asList(effectiveJava, jcip, secondBloch));
        assertThat(service.authorCount()).isEqualTo(2);
    }
}
