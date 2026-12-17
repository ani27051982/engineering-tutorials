package com.tutorials.springboot4.versioning;

import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import com.tutorials.springboot4.catalog.Book;
import com.tutorials.springboot4.catalog.BookService;
import com.tutorials.springboot4.catalog.Genre;

import jakarta.validation.Valid;

import org.jspecify.annotations.Nullable;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The book API in two versions at the same URLs. Which handler runs depends on the
 * {@code API-Version} header, configured by Boot from {@code spring.mvc.apiversion.*}.
 *
 * <ul>
 *   <li>{@code version = "1.0"} / {@code "2.0"}: exactly that version.</li>
 *   <li>{@code version = "1.0+"}: baseline, 1.0 and later (endpoints that never changed).</li>
 *   <li>Without the header the default 1.0 applies; an unknown version is a 400 problem.</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
@RestController
@RequestMapping("/api/books")
public class BookController {

    private final BookService books;

    /**
     * @param books the catalogue service
     */
    public BookController(BookService books) {
        this.books = books;
    }

    /**
     * @param genre optional filter
     * @return books, 1.0 shape
     */
    @GetMapping(version = "1.0")
    public List<BookV1> listV1(@RequestParam(required = false) @Nullable Genre genre) {
        return books.byGenre(genre).stream().map(BookV1::from).toList();
    }

    /**
     * @param genre optional filter
     * @return books, 2.0 shape
     */
    @GetMapping(version = "2.0")
    public List<BookV2> listV2(@RequestParam(required = false) @Nullable Genre genre) {
        return books.byGenre(genre).stream().map(BookV2::from).toList();
    }

    /**
     * @param id catalogue id
     * @return the book, 1.0 shape
     */
    @GetMapping(path = "/{id}", version = "1.0")
    public BookV1 getV1(@PathVariable long id) {
        return BookV1.from(books.get(id));
    }

    /**
     * @param id catalogue id
     * @return the book, 2.0 shape
     */
    @GetMapping(path = "/{id}", version = "2.0")
    public BookV2 getV2(@PathVariable long id) {
        return BookV2.from(books.get(id));
    }

    /**
     * @return {"count": n}, the same for every version
     */
    @GetMapping(path = "/count", version = "1.0+")
    public Map<String, Long> count() {
        return Map.of("count", books.count());
    }

    /**
     * Creates a book (2.0 only). {@code @Valid} runs Bean Validation first; violations become a
     * 400 problem detail listing the invalid fields.
     *
     * @param request the new book
     * @return 201 Created with a Location header
     */
    @PostMapping(version = "2.0")
    public ResponseEntity<BookV2> create(@Valid @RequestBody NewBookRequest request) {
        // After @Valid the @NotNull fields are known to be present; requireNonNull states that to
        // the null checker (and fails loudly if validation were ever switched off).
        Book saved = books.add(Objects.requireNonNull(request.isbn()), Objects.requireNonNull(request.title()),
                request.subtitle(), String.join(" & ", Objects.requireNonNull(request.authors())), request.year(),
                Objects.requireNonNull(request.genre()));
        BookV2 body = BookV2.from(saved);
        return ResponseEntity.created(URI.create("/api/books/" + body.id())).body(body);
    }
}
