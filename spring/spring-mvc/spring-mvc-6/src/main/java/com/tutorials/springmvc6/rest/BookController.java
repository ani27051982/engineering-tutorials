package com.tutorials.springmvc6.rest;

import com.tutorials.springmvc6.catalog.Book;
import com.tutorials.springmvc6.catalog.BookService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Positive;
import org.springframework.http.CacheControl;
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
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import java.net.URI;
import java.time.Duration;
import java.util.List;

/**
 * CRUD on {@code /api/books}, now with Spring 6.1's <em>built-in method validation</em>.
 *
 * <p>In spring-mvc-5 the {@code limit} range was checked by hand and the {@code id} was not
 * checked at all. Since 6.1, Spring MVC validates constraint annotations placed directly on
 * {@code @PathVariable}, {@code @RequestParam} and other method parameters, without
 * {@code @Validated} on the class or an AOP proxy. A violation raises
 * {@code HandlerMethodValidationException}, which {@code problem.GlobalExceptionHandler} renders
 * as a 400 problem detail.
 *
 * @author Animesh Kumar Dubey
 */
@RestController
@RequestMapping("/api/books")
public class BookController {

    private final BookService service;

    /**
     * @param service the catalogue service from the root context
     */
    public BookController(BookService service) {
        this.service = service;
    }

    /**
     * {@code GET /api/books?author=..&limit=..}
     *
     * @param author optional author filter
     * @param limit  1..100, validated by the framework (6.1)
     * @return matching books
     */
    @GetMapping
    public List<Book> list(@RequestParam(required = false) String author,
                           @RequestParam(defaultValue = "20") @Min(1) @Max(BookService.MAX_LIMIT) int limit) {
        return service.list(author, limit);
    }

    /**
     * {@code GET /api/books/{id}}
     *
     * @param id must be positive (validated by the framework)
     * @return the book with a one-minute cache hint
     */
    @GetMapping("/{id}")
    public ResponseEntity<Book> get(@PathVariable @Positive long id) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.maxAge(Duration.ofMinutes(1)))
                .body(service.get(id));
    }

    /**
     * {@code POST /api/books}
     *
     * @param request the validated body
     * @return 201 with Location
     */
    @PostMapping
    public ResponseEntity<Book> create(@Valid @RequestBody BookRequest request) {
        Book saved = service.create(request.toBook());
        URI location = ServletUriComponentsBuilder.fromCurrentRequestUri()
                .path("/{id}").buildAndExpand(saved.id()).toUri();
        return ResponseEntity.created(location).body(saved);
    }

    /**
     * {@code PUT /api/books/{id}}
     *
     * @param id      positive id
     * @param request the validated body
     * @return the updated book
     */
    @PutMapping("/{id}")
    public Book update(@PathVariable @Positive long id, @Valid @RequestBody BookRequest request) {
        return service.update(id, request.toBook());
    }

    /**
     * {@code DELETE /api/books/{id}}
     *
     * @param id positive id
     * @return 204
     */
    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable @Positive long id) {
        service.delete(id);
        return ResponseEntity.noContent().build();
    }
}
