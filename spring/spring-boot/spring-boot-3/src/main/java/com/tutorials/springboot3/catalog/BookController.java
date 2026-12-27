package com.tutorials.springboot3.catalog;

import com.tutorials.springboot3.httpclient.PricedBook;
import com.tutorials.springboot3.httpclient.PricingService;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.List;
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
 * REST API of the catalogue under {@code /api/books}. Errors are {@code application/problem+json}.
 *
 * @author Animesh Kumar Dubey
 */
@RestController
@RequestMapping("/api/books")
public class BookController {

    private final BookService books;
    private final PricingService pricing;

    /**
     * @param books   catalogue logic
     * @param pricing calls the external pricing service
     */
    public BookController(BookService books, PricingService pricing) {
        this.books = books;
        this.pricing = pricing;
    }

    /**
     * @param author optional author filter
     * @return books sorted by title
     */
    @GetMapping
    public List<BookResponse> list(@RequestParam(required = false) String author) {
        return books.list(author);
    }

    /**
     * @param id book id
     * @return the book, or a 404 problem
     */
    @GetMapping("/{id}")
    public BookResponse get(@PathVariable long id) {
        return books.get(id);
    }

    /**
     * {@code GET /api/books/{id}/price}: the book plus a quote from the pricing service
     * (called through the declarative HTTP interface client).
     *
     * @param id book id
     * @return book with its price, or without one when the pricing service has none; a 502 problem when
     *         that service fails
     */
    @GetMapping("/{id}/price")
    public PricedBook price(@PathVariable long id) {
        BookResponse book = books.get(id);
        return new PricedBook(book, pricing.quote(book.isbn()).orElse(null));
    }

    /**
     * @param request validated body
     * @return 201 with Location header
     */
    @PostMapping
    public ResponseEntity<BookResponse> create(@Valid @RequestBody BookRequest request) {
        BookResponse created = books.create(request);
        URI location = ServletUriComponentsBuilder.fromCurrentRequestUri().path("/{id}").buildAndExpand(created.id()).toUri();
        return ResponseEntity.created(location).body(created);
    }

    /**
     * @param id book id
     * @return 204
     */
    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable long id) {
        books.delete(id);
        return ResponseEntity.noContent().build();
    }
}
