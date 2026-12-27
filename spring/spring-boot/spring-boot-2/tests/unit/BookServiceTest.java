package unit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.tutorials.springboot2.autoconfig.IsbnValidator;
import com.tutorials.springboot2.catalog.Book;
import com.tutorials.springboot2.catalog.BookNotFoundException;
import com.tutorials.springboot2.catalog.BookRepository;
import com.tutorials.springboot2.catalog.BookRequest;
import com.tutorials.springboot2.catalog.BookResponse;
import com.tutorials.springboot2.catalog.BookService;
import com.tutorials.springboot2.catalog.InvalidBookException;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import support.SampleBooks;

/**
 * Unit tests of {@link BookService} with a Mockito mock repository: the business rules are tested
 * without a database or a Spring context. Constructor injection is what makes this so easy.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
@ExtendWith(MockitoExtension.class)
class BookServiceTest {

    @Mock
    private BookRepository repository;

    private BookService service;

    @BeforeEach
    void setUp() {
        service = new BookService(repository, new IsbnValidator(true));
    }

    @Test
    void createNormalisesIsbnAndTrimsText() {
        when(repository.findByIsbn("9780134757599")).thenReturn(Optional.empty());
        when(repository.save(any(Book.class))).thenAnswer(inv -> inv.getArgument(0));
        BookRequest request = SampleBooks.refactoring();
        request.setTitle("  Refactoring  ");

        BookResponse response = service.create(request);

        // Capture what was actually handed to the repository.
        ArgumentCaptor<Book> saved = ArgumentCaptor.forClass(Book.class);
        verify(repository).save(saved.capture());
        assertThat(saved.getValue().getIsbn()).isEqualTo("9780134757599");
        assertThat(response.getTitle()).isEqualTo("Refactoring");
    }

    @Test
    void createRejectsBadCheckDigitWithoutTouchingTheDatabase() {
        BookRequest request = SampleBooks.refactoring();
        request.setIsbn("978-0-13-475759-0");

        assertThatThrownBy(() -> service.create(request))
                .isInstanceOf(InvalidBookException.class)
                .extracting("code").isEqualTo("invalid-isbn");
        verify(repository, never()).save(any());
    }

    @Test
    void createRejectsDuplicateIsbn() {
        when(repository.findByIsbn("9780134757599"))
                .thenReturn(Optional.of(new Book("9780134757599", "Refactoring", "Martin Fowler", 2018, 1)));

        assertThatThrownBy(() -> service.create(SampleBooks.refactoring()))
                .isInstanceOf(InvalidBookException.class)
                .extracting("code").isEqualTo("duplicate-isbn");
    }

    @Test
    void createReportsADuplicateThatAnotherRequestInsertedMeanwhile() {
        // The check saw nothing, then the unique constraint refused the INSERT.
        when(repository.findByIsbn("9780134757599")).thenReturn(Optional.empty());
        when(repository.save(any(Book.class))).thenThrow(new DataIntegrityViolationException("unique constraint"));

        assertThatThrownBy(() -> service.create(SampleBooks.refactoring()))
                .isInstanceOf(InvalidBookException.class)
                .extracting("code").isEqualTo("duplicate-isbn");
    }

    @Test
    void getThrowsNotFoundForUnknownId() {
        when(repository.findById(42L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.get(42L))
                .isInstanceOf(BookNotFoundException.class)
                .hasMessage("Book 42 not found");
    }

    @Test
    void listWithBlankAuthorReturnsEverything() {
        when(repository.findAllByOrderByTitleAsc())
                .thenReturn(List.of(new Book("9780134757599", "Refactoring", "Martin Fowler", 2018, 1)));

        assertThat(service.list("  ")).extracting(BookResponse::getTitle).containsExactly("Refactoring");
    }

    @Test
    void listWithAuthorUsesTheDerivedQuery() {
        when(repository.findByAuthorIgnoreCaseOrderByTitleAsc("martin fowler")).thenReturn(List.of());

        assertThat(service.list(" martin fowler ")).isEmpty();
        verify(repository, never()).findAllByOrderByTitleAsc();
    }

    @Test
    void deleteUnknownIdThrows() {
        when(repository.deleteOneById(7L)).thenReturn(0);

        assertThatThrownBy(() -> service.delete(7L)).isInstanceOf(BookNotFoundException.class);
    }
}
