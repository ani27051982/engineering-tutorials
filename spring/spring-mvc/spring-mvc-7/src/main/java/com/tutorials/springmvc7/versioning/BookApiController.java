package com.tutorials.springmvc7.versioning;

import java.net.URI;
import java.util.List;
import java.util.Map;

import com.tutorials.springmvc7.catalog.Book;
import com.tutorials.springmvc7.catalog.BookService;
import com.tutorials.springmvc7.catalog.Genre;
import com.tutorials.springmvc7.catalog.InvalidBookException;

import org.jspecify.annotations.Nullable;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The book API in two versions, served from the SAME URLs.
 *
 * <p>Spring 7 adds a {@code version} attribute to {@code @RequestMapping} and its shortcuts. The
 * version of a request is resolved by the configured {@code ApiVersionStrategy} (here: the
 * {@code API-Version} header, default 1.0) and then takes part in mapping, just like the path or
 * the HTTP method:
 * <ul>
 *   <li>{@code version = "1.0"}: only requests for exactly 1.0.</li>
 *   <li>{@code version = "2.0"}: only 2.0.</li>
 *   <li>{@code version = "1.0+"}: a <em>baseline</em> version: 1.0 and every later version, until a
 *       more specific mapping takes over. Endpoints that did not change need no copy per version.</li>
 *   <li>A version nobody maps (e.g. 3.0) is rejected with 400 before any controller runs.</li>
 * </ul>
 * Before Spring 7 this needed custom {@code RequestCondition}s or URL prefixes such as /v1, /v2.
 *
 * @author Animesh Kumar Dubey
 */
@RestController
@RequestMapping("/api/books")
public class BookApiController {

    private final BookService books;

    /**
     * @param books the catalogue service (from the root context)
     */
    public BookApiController(BookService books) {
        this.books = books;
    }

    /**
     * @return every book in the 1.0 shape
     */
    @GetMapping(version = ApiVersions.V1)
    public List<BookV1> listV1() {
        return books.all().stream().map(BookV1::from).toList();
    }

    /**
     * @return every book in the 2.0 shape
     */
    @GetMapping(version = ApiVersions.V2)
    public List<BookV2> listV2() {
        return books.all().stream().map(BookV2::from).toList();
    }

    /**
     * @param id catalogue id
     * @return the book in the 1.0 shape
     */
    @GetMapping(path = "/{id}", version = ApiVersions.V1)
    public BookV1 getV1(@PathVariable long id) {
        return BookV1.from(books.get(id));
    }

    /**
     * @param id catalogue id
     * @return the book in the 2.0 shape
     */
    @GetMapping(path = "/{id}", version = ApiVersions.V2)
    public BookV2 getV2(@PathVariable long id) {
        return BookV2.from(books.get(id));
    }

    /**
     * Unchanged between versions, so it is mapped once with a baseline version.
     *
     * @return {"count": n}
     */
    @GetMapping(path = "/count", version = "1.0+")
    public Map<String, Integer> count() {
        return Map.of("count", books.count());
    }

    /**
     * Creating books arrived with 2.0. A 1.0 POST matches no mapping and gets 404 (version 1.0
     * itself is valid, so it is not a 400 "unsupported version").
     *
     * @param request the new book
     * @return 201 with a Location header and the stored book
     */
    @PostMapping(version = ApiVersions.V2)
    public ResponseEntity<BookV2> create(@RequestBody NewBookRequest request) {
        // Null checks for the optional JSON fields: the service only accepts non-null values.
        if (request.isbn() == null || request.title() == null || request.authors() == null
                || request.authors().isEmpty() || request.genre() == null) {
            throw new InvalidBookException("isbn, title, authors and genre are required");
        }
        // The authors are stored as one string joined with " & " and split again by BookV2, so a
        // null, a blank or a name containing "&" would come back as other authors than were sent.
        for (@Nullable String author : request.authors()) {
            if (author == null || author.isBlank() || author.contains("&")) {
                throw new InvalidBookException("every author needs a name without '&'");
            }
        }
        Genre genre = request.genre();
        Book saved = books.add(request.isbn(), request.title(), request.subtitle(),
                String.join(" & ", request.authors()), request.year(), genre);
        return ResponseEntity.created(URI.create("/api/books/" + saved.id())).body(BookV2.from(saved));
    }
}
