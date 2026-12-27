package unit;

import com.tutorials.springmvc5.catalog.Book;
import com.tutorials.springmvc5.catalog.BookNotFoundException;
import com.tutorials.springmvc5.catalog.BookService;
import com.tutorials.springmvc5.catalog.DuplicateIsbnException;
import com.tutorials.springmvc5.errors.GlobalExceptionHandler;
import com.tutorials.springmvc5.rest.BookController;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.Collections;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Unit tests for {@link BookController} with <em>standalone</em> MockMvc: only this controller
 * and the advice are registered (no application context), and the service is a Mockito mock.
 *
 * <p>Standalone MockMvc still runs the real Spring MVC request pipeline (argument binding,
 * validation, message converters, exception handlers), so these tests check the HTTP contract of
 * the controller without starting a server.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class BookControllerTest {

    private BookService service;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        service = Mockito.mock(BookService.class);
        mvc = MockMvcBuilders.standaloneSetup(new BookController(service))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    void getReturnsTheBookWithCacheHeader() throws Exception {
        when(service.get(1)).thenReturn(new Book(1L, "Effective Java", "Joshua Bloch", "9780134685991", 2018));
        mvc.perform(get("/api/books/1"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "max-age=60"))
                .andExpect(jsonPath("$.title").value("Effective Java"));
    }

    @Test
    void unknownIdBecomes404WithErrorBody() throws Exception {
        when(service.get(9)).thenThrow(new BookNotFoundException(9));
        mvc.perform(get("/api/books/9"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("Not Found"))
                .andExpect(jsonPath("$.path").value("/api/books/9"));
    }

    @Test
    void nonNumericIdBecomes400NotA500() throws Exception {
        mvc.perform(get("/api/books/abc"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Parameter 'id' has an invalid value 'abc'"));
    }

    @Test
    void optionalAuthorParameterIsPassedThrough() throws Exception {
        when(service.list(Optional.of("bloch"), 20)).thenReturn(Collections.<Book>emptyList());
        mvc.perform(get("/api/books").param("author", "bloch"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").isEmpty());
    }

    @Test
    void limitOutOfRangeIsRejectedWithResponseStatusException() throws Exception {
        mvc.perform(get("/api/books").param("limit", "0"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("limit must be between 1 and 100"));
    }

    @Test
    void createReturns201WithLocation() throws Exception {
        when(service.create(any())).thenAnswer(call -> ((Book) call.getArgument(0)).withId(4));
        // The query of the POST must not end up in the address of the new book.
        mvc.perform(post("/api/books?source=import").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"Clean Code\",\"author\":\"Robert C. Martin\",\"isbn\":\"9780132350884\",\"year\":2008}"))
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", "http://localhost/api/books/4"))
                .andExpect(jsonPath("$.id").value(4));
    }

    @Test
    void invalidBodyReturnsSortedFieldErrors() throws Exception {
        mvc.perform(post("/api/books").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"\",\"author\":\"X\",\"isbn\":\"123\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fieldErrors.isbn").value("must be a valid ISBN-13"))
                .andExpect(jsonPath("$.fieldErrors.title").exists())
                .andExpect(jsonPath("$.fieldErrors.year").value("must not be null"));
    }

    @Test
    void duplicateIsbnBecomes409() throws Exception {
        when(service.create(any())).thenThrow(new DuplicateIsbnException("9780132350884"));
        mvc.perform(post("/api/books").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"Clean Code\",\"author\":\"Robert C. Martin\",\"isbn\":\"9780132350884\",\"year\":2008}"))
                .andExpect(status().isConflict());
    }

    @Test
    void isbnTakenBetweenCheckAndInsertBecomes409() throws Exception {
        // What the store throws when another server inserted the same ISBN a moment earlier.
        when(service.create(any())).thenThrow(new DataIntegrityViolationException("ORA-00001 ... UK_BOOKS_ISBN"));
        mvc.perform(post("/api/books").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"Clean Code\",\"author\":\"Robert C. Martin\",\"isbn\":\"9780132350884\",\"year\":2008}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("A book with this ISBN already exists"));
    }

    @Test
    void malformedJsonBecomes400() throws Exception {
        mvc.perform(post("/api/books").contentType(MediaType.APPLICATION_JSON).content("{not json"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Malformed JSON request body"));
    }

    @Test
    void deleteReturns204() throws Exception {
        mvc.perform(delete("/api/books/2")).andExpect(status().isNoContent());
        Mockito.verify(service).delete(eq(2L));
    }
}
