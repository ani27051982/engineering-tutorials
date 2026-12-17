package unit;

import com.tutorials.springmvc5.catalog.Book;
import com.tutorials.springmvc5.catalog.BookService;
import com.tutorials.springmvc5.functional.BookHandler;
import com.tutorials.springmvc5.functional.LimitGuard;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.http.HttpStatus;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.servlet.function.EntityResponse;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;

import java.util.Collections;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

/**
 * Unit tests for the functional endpoint pieces: handler functions and the filter function are
 * ordinary objects, so they can be called directly with a {@link ServerRequest} built from a
 * mock servlet request, and their {@link ServerResponse} inspected without any HTTP.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class FunctionalEndpointTest {

    private BookService service;
    private BookHandler handler;

    @BeforeEach
    void setUp() {
        service = Mockito.mock(BookService.class);
        handler = new BookHandler(service);
    }

    /** Builds a ServerRequest; no message converters are needed because nothing reads a body. */
    private static ServerRequest request(MockHttpServletRequest servletRequest) {
        return ServerRequest.create(servletRequest, Collections.<HttpMessageConverter<?>>emptyList());
    }

    @Test
    void listHandlerReturnsAnEntityResponseWithTheBooks() {
        Book book = new Book(1L, "Effective Java", "Joshua Bloch", "9780134685991", 2018);
        when(service.list(Optional.of("bloch"), 5)).thenReturn(Collections.singletonList(book));
        MockHttpServletRequest servletRequest = new MockHttpServletRequest("GET", "/fn/books");
        servletRequest.addParameter("author", "bloch");
        servletRequest.addParameter("limit", "5");

        ServerResponse response = handler.list(request(servletRequest));

        assertThat(response.statusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.headers().getFirst(BookHandler.HANDLED_BY)).isEqualTo("router-function");
        // body(...) produces an EntityResponse, which exposes the object before serialisation.
        @SuppressWarnings("unchecked")
        List<Book> body = ((EntityResponse<List<Book>>) response).entity();
        assertThat(body).containsExactly(book);
    }

    @Test
    void limitGuardShortCircuitsAnInvalidLimit() throws Exception {
        MockHttpServletRequest servletRequest = new MockHttpServletRequest("GET", "/fn/books");
        servletRequest.addParameter("limit", "500");
        // The "next" handler must never run for an invalid limit.
        ServerResponse response = new LimitGuard().filter(request(servletRequest),
                req -> { throw new AssertionError("handler must not be called"); });
        assertThat(response.statusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void limitGuardLetsValidOrMissingLimitsThrough() throws Exception {
        MockHttpServletRequest withLimit = new MockHttpServletRequest("GET", "/fn/books");
        withLimit.addParameter("limit", "10");
        LimitGuard guard = new LimitGuard();
        assertThat(guard.filter(request(withLimit), req -> ServerResponse.ok().build()).statusCode()).isEqualTo(HttpStatus.OK);
        MockHttpServletRequest without = new MockHttpServletRequest("GET", "/fn/books");
        assertThat(guard.filter(request(without), req -> ServerResponse.noContent().build()).statusCode())
                .isEqualTo(HttpStatus.NO_CONTENT);
    }
}
