package com.tutorials.springmvc7.httpservice;

import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

import com.tutorials.springmvc7.catalog.Book;
import com.tutorials.springmvc7.catalog.BookService;
import com.tutorials.springmvc7.catalog.Genre;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Server side of the "ops" HTTP service group: catalogue statistics.
 *
 * <p>The endpoint has no {@code version} attribute, so it matches every API version: versioning
 * is opt-in per mapping.
 *
 * @author Animesh Kumar Dubey
 */
@RestController
public class StatsController {

    private final BookService books;

    /**
     * @param books the catalogue service
     */
    public StatsController(BookService books) {
        this.books = books;
    }

    /**
     * @return number of books and books per genre (TreeMap: keys in a stable order)
     */
    @GetMapping("/api/ops/stats")
    public CatalogStats stats() {
        Map<Genre, Long> perGenre = books.all().stream()
                .collect(Collectors.groupingBy(Book::genre, TreeMap::new, Collectors.counting()));
        return new CatalogStats(books.count(), perGenre);
    }

    /**
     * Response of {@code GET /api/ops/stats}; also the type the {@link OpsClient} reads.
     *
     * @param books   total number of books
     * @param byGenre books per genre
     */
    public record CatalogStats(int books, Map<Genre, Long> byGenre) {

        /**
         * Convenience for callers that only care about one genre.
         *
         * @param genre the genre
         * @return how many books it has (0 when absent)
         */
        public long count(Genre genre) {
            return byGenre.getOrDefault(genre, 0L);
        }
    }
}
