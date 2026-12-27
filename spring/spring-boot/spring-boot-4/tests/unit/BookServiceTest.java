package unit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Optional;

import com.tutorials.springboot4.catalog.Book;
import com.tutorials.springboot4.catalog.BookNotFoundException;
import com.tutorials.springboot4.catalog.BookRepository;
import com.tutorials.springboot4.catalog.BookService;
import com.tutorials.springboot4.catalog.Genre;
import com.tutorials.springboot4.catalog.InvalidBookException;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;

/**
 * Unit tests of {@link BookService} with a Mockito mock for the repository.
 *
 * <p>Boot 4 removed {@code MockitoTestExecutionListener}: plain {@code @Mock} fields need
 * Mockito's own {@link MockitoExtension}, as here.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
@ExtendWith(MockitoExtension.class)
class BookServiceTest {

    @Mock
    private BookRepository repository;

    @InjectMocks
    private BookService service;

    /** Unknown id: an ErrorResponseException that already carries a 404 problem. */
    @Test
    void unknownIdIsBookNotFoundProblem() {
        when(repository.findById(9L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.get(9))
                .isInstanceOfSatisfying(BookNotFoundException.class, ex -> {
                    assertThat(ex.getStatusCode().value()).isEqualTo(404);
                    assertThat(ex.getBody().getProperties()).containsEntry("bookId", 9L);
                });
    }

    /** A valid book is saved with stripped text and a null subtitle for blanks. */
    @Test
    void addSavesCleanedBook() {
        when(repository.findByIsbn("9781617294945")).thenReturn(Optional.empty());
        when(repository.save(any(Book.class))).thenAnswer(call -> call.getArgument(0));

        Book saved = service.add("9781617294945", " Spring in Action ", " ", "Craig Walls", 2022, Genre.SOFTWARE);

        assertThat(saved.getTitle()).isEqualTo("Spring in Action");
        assertThat(saved.getSubtitle()).isNull();
    }

    /** Business rules are checked before anything is saved. */
    @Test
    void invalidIsbnIsRejectedWithoutSaving() {
        assertThatThrownBy(() -> service.add("12", "T", null, "A", 2000, Genre.FICTION))
                .isInstanceOf(InvalidBookException.class);
        verify(repository, never()).save(any());
    }

    /** Duplicate ISBNs are refused. */
    @Test
    void duplicateIsbnIsRejected() {
        when(repository.findByIsbn("9780134685991"))
                .thenReturn(Optional.of(new Book("9780134685991", "Effective Java", null, "Joshua Bloch", 2018, Genre.SOFTWARE)));
        assertThatThrownBy(() -> service.add("9780134685991", "Copy", null, "X", 2020, Genre.SOFTWARE))
                .isInstanceOfSatisfying(InvalidBookException.class,
                        ex -> assertThat(ex.getBody().getDetail()).contains("already exists"));
    }

    /** The check saw nothing, but another request inserted the ISBN before our INSERT ran. */
    @Test
    void duplicateInsertedMeanwhileIsRejectedToo() {
        when(repository.findByIsbn("9780134685991")).thenReturn(Optional.empty());
        when(repository.save(any(Book.class))).thenThrow(new DataIntegrityViolationException("unique constraint"));
        assertThatThrownBy(() -> service.add("9780134685991", "Copy", null, "X", 2020, Genre.SOFTWARE))
                .isInstanceOfSatisfying(InvalidBookException.class,
                        ex -> assertThat(ex.getBody().getDetail()).contains("already exists"));
    }

    /** The author column holds all names joined together, so their total length counts. */
    @Test
    void authorsThatDoNotFitTheColumnAreRejected() {
        String authors = "A".repeat(200) + " & " + "B".repeat(60);
        assertThatThrownBy(() -> service.add("9780134685991", "T", null, authors, 2020, Genre.SOFTWARE))
                .isInstanceOf(InvalidBookException.class);
        verify(repository, never()).save(any());
    }

    /** A null genre filter means "everything". */
    @Test
    void nullGenreListsAllBooks() {
        service.byGenre(null);
        verify(repository).findAllByOrderById();
        service.byGenre(Genre.HISTORY);
        verify(repository).findByGenreOrderById(Genre.HISTORY);
    }
}
