package unit;

import com.tutorials.springmvc6.catalog.Book;
import com.tutorials.springmvc6.catalog.BookNotFoundException;
import com.tutorials.springmvc6.catalog.BookService;
import com.tutorials.springmvc6.catalog.DuplicateIsbnException;
import com.tutorials.springmvc6.problem.GlobalExceptionHandler;
import com.tutorials.springmvc6.rest.BookController;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Unit tests for {@link BookController} with {@link MockMvcTester}, Spring 6.2's AssertJ-based
 * MockMvc: requests are built fluently and results are asserted with {@code assertThat(...)},
 * instead of the static {@code perform(...).andExpect(...)} chains of classic MockMvc.
 *
 * <p>The controller and advice are registered standalone; the service is a Mockito mock.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class BookControllerTest {

    private BookService service;
    private MockMvcTester mvc;

    @BeforeEach
    void setUp() {
        service = Mockito.mock(BookService.class);
        // MockMvcTester.create wraps any MockMvc, here a standalone one with the advice.
        mvc = MockMvcTester.create(MockMvcBuilders.standaloneSetup(new BookController(service))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build());
    }

    private static final String VALID = """
            {"title":"Clean Code","author":"Robert C. Martin","isbn":"9780132350884","year":2008}
            """;

    @Test
    void getReturnsTheBookAsJson() {
        when(service.get(1)).thenReturn(new Book(1L, "Effective Java", "Joshua Bloch", "9780134685991", 2018));
        assertThat(mvc.get().uri("/api/books/1"))
                .hasStatusOk()
                .hasHeader("Cache-Control", "max-age=60")
                .bodyJson().extractingPath("$.title").isEqualTo("Effective Java");
    }

    @Test
    void unknownIdIsAProblemDetail() {
        when(service.get(9)).thenThrow(new BookNotFoundException(9));
        assertThat(mvc.get().uri("/api/books/9"))
                .hasStatus(HttpStatus.NOT_FOUND)
                .hasContentType(MediaType.APPLICATION_PROBLEM_JSON)
                .bodyJson().extractingPath("$.bookId").isEqualTo(9);
    }

    @Test
    void builtInMethodValidationRejectsLimitOutOfRange() {
        // @Min(1) on a @RequestParam is enforced by Spring MVC itself since 6.1.
        assertThat(mvc.get().uri("/api/books?limit=0"))
                .hasStatus(HttpStatus.BAD_REQUEST)
                .bodyJson().extractingPath("$.errors.limit").isEqualTo("must be greater than or equal to 1");
        verifyNoInteractions(service); // the controller method never ran
    }

    @Test
    void builtInMethodValidationRejectsNonPositiveId() {
        assertThat(mvc.get().uri("/api/books/-1"))
                .hasStatus(HttpStatus.BAD_REQUEST)
                .bodyJson().extractingPath("$.errors.id").isEqualTo("must be greater than 0");
    }

    @Test
    void createReturns201AndLocation() {
        when(service.create(any())).thenAnswer(call -> ((Book) call.getArgument(0)).withId(4));
        // The query of the POST must not end up in the address of the new book.
        assertThat(mvc.post().uri("/api/books?source=import").contentType(MediaType.APPLICATION_JSON).content(VALID))
                .hasStatus(HttpStatus.CREATED)
                .hasHeader("Location", "http://localhost/api/books/4");
    }

    @Test
    void invalidBodyOnCreateIsMethodArgumentNotValid() {
        assertThat(mvc.post().uri("/api/books").contentType(MediaType.APPLICATION_JSON)
                .content("{\"title\":\"\",\"author\":\"A\",\"isbn\":\"9780132350884\",\"year\":2008}"))
                .hasStatus(HttpStatus.BAD_REQUEST)
                .bodyJson().extractingPath("$.errors.title").isEqualTo("must not be blank");
    }

    @Test
    void invalidBodyOnUpdateIsReportedByMethodValidation() {
        // update(...) also has a constrained @PathVariable, so the whole method is validated at
        // once and the body errors arrive as HandlerMethodValidationException: same JSON shape.
        assertThat(mvc.put().uri("/api/books/1").contentType(MediaType.APPLICATION_JSON)
                .content("{\"title\":\"T\",\"author\":\"A\",\"isbn\":\"123\",\"year\":2008}"))
                .hasStatus(HttpStatus.BAD_REQUEST)
                .bodyJson().extractingPath("$.errors.isbn").isEqualTo("must be a valid ISBN-13");
    }

    @Test
    void duplicateIsbnIsAConflictProblem() {
        when(service.create(any())).thenThrow(new DuplicateIsbnException("9780132350884"));
        assertThat(mvc.post().uri("/api/books").contentType(MediaType.APPLICATION_JSON).content(VALID))
                .hasStatus(HttpStatus.CONFLICT)
                .bodyJson().extractingPath("$.type").isEqualTo("https://catalog.example.org/problems/duplicate-isbn");
    }

    @Test
    void listPassesTheOptionalAuthor() {
        when(service.list("bloch", 20)).thenReturn(List.of());
        assertThat(mvc.get().uri("/api/books?author=bloch")).hasStatusOk().bodyJson().isEqualTo("[]");
    }

    @Test
    void isbnTakenBetweenCheckAndInsertIsTheSameConflictProblem() {
        // What the store throws when another server inserted the same ISBN a moment earlier.
        when(service.create(any())).thenThrow(new DataIntegrityViolationException("ORA-00001 ... UK_BOOKS_ISBN"));
        assertThat(mvc.post().uri("/api/books").contentType(MediaType.APPLICATION_JSON)
                .content("{\"title\":\"Clean Code\",\"author\":\"Robert C. Martin\",\"isbn\":\"9780132350884\",\"year\":2008}"))
                .hasStatus(HttpStatus.CONFLICT)
                .bodyJson().isLenientlyEqualTo("{\"title\":\"Duplicate ISBN\",\"detail\":\"A book with this ISBN already exists\"}");
    }
}
