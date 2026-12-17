package com.tutorials.springmvc5.functional;

import com.tutorials.springmvc5.catalog.Book;
import com.tutorials.springmvc5.catalog.BookService;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;

import java.util.List;
import java.util.Optional;

/**
 * Handler functions for the functional (RouterFunction) version of the read-only book API.
 *
 * <p>Spring 5.0 introduced functional endpoints for WebFlux; Spring 5.2 brought the same model to
 * Servlet-based Web MVC ({@code org.springframework.web.servlet.function}). Instead of
 * annotations, a handler is just a function {@code ServerRequest -> ServerResponse}; routing is
 * plain code in {@link BookRouterConfig}. Each method here has that shape, so a method reference
 * like {@code handler::list} is a {@code HandlerFunction}.
 *
 * @author Animesh Kumar Dubey
 */
@Component
public class BookHandler {

    /** Response header that tells clients (and tests) which programming model answered. */
    public static final String HANDLED_BY = "X-Handled-By";

    private final BookService service;

    /**
     * @param service the shared catalogue service from the root context
     */
    public BookHandler(BookService service) {
        this.service = service;
    }

    /**
     * {@code GET /fn/books?author=..&limit=..}. The limit was already checked by
     * {@link LimitGuard}, so parsing it here cannot fail.
     *
     * @param request the incoming request
     * @return 200 with the books as JSON
     */
    public ServerResponse list(ServerRequest request) {
        // request.param(...) returns Optional<String>: absent parameters need no null checks.
        Optional<String> author = request.param("author");
        int limit = request.param("limit").map(Integer::parseInt).orElse(20);
        List<Book> books = service.list(author, limit);
        return ServerResponse.ok()
                .contentType(MediaType.APPLICATION_JSON)
                .header(HANDLED_BY, "router-function")
                .body(books);
    }

    /**
     * {@code GET /fn/books/{id}}. An unknown id throws BookNotFoundException, which the route's
     * {@code onError} turns into a 404 (controller advice does not cover functional routes).
     *
     * @param request the incoming request
     * @return 200 with the book as JSON
     */
    public ServerResponse get(ServerRequest request) {
        long id = Long.parseLong(request.pathVariable("id"));
        return ServerResponse.ok()
                .contentType(MediaType.APPLICATION_JSON)
                .header(HANDLED_BY, "router-function")
                .body(service.get(id));
    }
}
