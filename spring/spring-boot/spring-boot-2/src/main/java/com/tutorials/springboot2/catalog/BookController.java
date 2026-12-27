package com.tutorials.springboot2.catalog;

import java.net.URI;
import java.util.List;
import javax.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

/**
 * REST API of the catalogue under {@code /api/books}.
 *
 * <p>The controller is intentionally thin: it maps HTTP to service calls and back. Validation
 * ({@code @Valid}) happens before the method body runs; errors are rendered by {@link ApiErrorHandler}.
 *
 * @author Animesh Kumar Dubey
 */
@RestController
@RequestMapping("/api/books")
public class BookController {

    private final BookService service;

    /**
     * @param service catalogue logic
     */
    public BookController(BookService service) {
        this.service = service;
    }

    /**
     * {@code GET /api/books[?author=...]}: all books sorted by title.
     *
     * @param author optional author filter
     * @return the books
     */
    @GetMapping
    public List<BookResponse> list(@RequestParam(required = false) String author) {
        return service.list(author);
    }

    /**
     * {@code GET /api/books/{id}}.
     *
     * @param id book id from the path
     * @return the book (404 via {@link ApiErrorHandler} if unknown)
     */
    @GetMapping("/{id}")
    public BookResponse get(@PathVariable long id) {
        return service.get(id);
    }

    /**
     * {@code POST /api/books}: 201 Created with a {@code Location} header pointing at the new book,
     * which is the REST convention for creating resources.
     *
     * @param request JSON body, validated by {@code @Valid}
     * @return 201 with the created book
     */
    @PostMapping
    public ResponseEntity<BookResponse> create(@Valid @RequestBody BookRequest request) {
        BookResponse created = service.create(request);
        // Builds http://host:port/api/books/{id} from the current request, so it works behind any port.
        URI location = ServletUriComponentsBuilder.fromCurrentRequestUri()
                .path("/{id}").buildAndExpand(created.getId()).toUri();
        return ResponseEntity.created(location).body(created);
    }

    /**
     * {@code DELETE /api/books/{id}}: 204 No Content on success.
     *
     * @param id book id
     * @return 204
     */
    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable long id) {
        service.delete(id);
        return ResponseEntity.noContent().build();
    }
}
