package com.tutorials.springmvc5.rest;

import com.tutorials.springmvc5.catalog.Book;
import com.tutorials.springmvc5.catalog.BookService;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import javax.validation.Valid;
import java.net.URI;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

/**
 * The annotated REST controller of the catalogue: CRUD on {@code /api/books}.
 *
 * <p>Shows the annotation model as it looks in Spring 5:
 * <ul>
 *   <li>{@code @RestController} = {@code @Controller} + {@code @ResponseBody} on every method,
 *       so return values are written as JSON by the message converters.</li>
 *   <li>Composed mappings ({@code @GetMapping}, {@code @PostMapping}, ...) instead of
 *       {@code @RequestMapping(method = ...)}.</li>
 *   <li>{@code @PathVariable}, {@code @RequestParam} (including {@link Optional} parameters, a
 *       Java 8 addition) and {@code @Valid @RequestBody} binding.</li>
 *   <li>{@link ResponseEntity} to control status, headers and body together.</li>
 *   <li>{@link ResponseStatusException} (new in 5.0) to fail with a status without writing a
 *       custom exception class.</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
@RestController
@RequestMapping("/api/books")
public class BookController {

    private final BookService service;

    /**
     * Constructor injection: with a single constructor Spring needs no {@code @Autowired}
     * (true since Spring 4.3), and the dependency can be {@code final}.
     *
     * @param service the catalogue service from the root context
     */
    public BookController(BookService service) {
        this.service = service;
    }

    /**
     * {@code GET /api/books?author=..&limit=..}
     *
     * @param author optional author filter; an {@link Optional} parameter means "not required"
     * @param limit  page size between 1 and {@link BookService#MAX_LIMIT}, default 20
     * @return the matching books (written as JSON, or CSV when the client asks for text/csv)
     */
    @GetMapping
    public List<Book> list(@RequestParam Optional<String> author,
                           @RequestParam(defaultValue = "20") int limit) {
        if (limit < 1 || limit > BookService.MAX_LIMIT) {
            // ResponseStatusException: status + reason in one line, no custom exception type.
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "limit must be between 1 and " + BookService.MAX_LIMIT);
        }
        return service.list(author, limit);
    }

    /**
     * {@code GET /api/books/{id}}: one book, with a caching hint for clients and proxies.
     *
     * @param id the id from the URL; converted from String to long by Spring
     * @return 200 with the book and {@code Cache-Control: max-age=60}
     */
    @GetMapping("/{id}")
    public ResponseEntity<Book> get(@PathVariable long id) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.maxAge(60, TimeUnit.SECONDS))
                .body(service.get(id)); // BookNotFoundException -> 404 via the controller advice
    }

    /**
     * {@code POST /api/books}: creates a book.
     *
     * <p>{@code @Valid} triggers Bean Validation before the method runs; a failure raises
     * {@code MethodArgumentNotValidException}, turned into a 400 by the controller advice.
     *
     * @param request the validated request body
     * @return 201 Created with a {@code Location} header pointing at the new book
     */
    @PostMapping
    public ResponseEntity<Book> create(@Valid @RequestBody BookRequest request) {
        Book saved = service.create(request.toBook());
        // Build the Location from the current request URL, so it is right behind any context path;
        // fromCurrentRequestUri leaves out the query string, fromCurrentRequest would keep it.
        URI location = ServletUriComponentsBuilder.fromCurrentRequestUri()
                .path("/{id}").buildAndExpand(saved.getId()).toUri();
        return ResponseEntity.created(location).body(saved);
    }

    /**
     * {@code PUT /api/books/{id}}: replaces a book.
     *
     * @param id      the id of the book to replace
     * @param request the validated new values
     * @return 200 with the updated book
     */
    @PutMapping("/{id}")
    public Book update(@PathVariable long id, @Valid @RequestBody BookRequest request) {
        return service.update(id, request.toBook());
    }

    /**
     * {@code DELETE /api/books/{id}}.
     *
     * @param id the id of the book to delete
     * @return 204 No Content (nothing left to show)
     */
    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable long id) {
        service.delete(id);
        return ResponseEntity.noContent().build();
    }
}
