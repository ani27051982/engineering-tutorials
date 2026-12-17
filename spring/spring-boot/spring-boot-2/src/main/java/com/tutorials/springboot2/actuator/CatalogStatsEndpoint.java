package com.tutorials.springboot2.actuator;

import com.tutorials.springboot2.catalog.BookRepository;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.boot.actuate.endpoint.annotation.Endpoint;
import org.springframework.boot.actuate.endpoint.annotation.ReadOperation;
import org.springframework.boot.actuate.endpoint.annotation.Selector;
import org.springframework.stereotype.Component;

/**
 * A custom Actuator endpoint at {@code /actuator/catalogstats}.
 *
 * <p>{@code @Endpoint} is technology-neutral: the same class is exposed over HTTP and JMX.
 * {@code @ReadOperation} maps to HTTP GET; a {@code @Selector} parameter becomes a path segment
 * ({@code /actuator/catalogstats/{author}}). Like every endpoint it must be exposed explicitly
 * ({@code management.endpoints.web.exposure.include}).
 *
 * @author Animesh Kumar Dubey
 */
@Component
@Endpoint(id = "catalogstats")
public class CatalogStatsEndpoint {

    private final BookRepository repository;

    /**
     * @param repository source of the numbers
     */
    public CatalogStatsEndpoint(BookRepository repository) {
        this.repository = repository;
    }

    /**
     * {@code GET /actuator/catalogstats}.
     *
     * @return total titles and copies
     */
    @ReadOperation
    public Map<String, Object> stats() {
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("books", repository.count());
        stats.put("copies", repository.totalCopies());
        return stats;
    }

    /**
     * {@code GET /actuator/catalogstats/{author}}.
     *
     * @param author author name (case-insensitive)
     * @return the author and how many of their titles are catalogued
     */
    @ReadOperation
    public Map<String, Object> byAuthor(@Selector String author) {
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("author", author);
        stats.put("books", repository.findByAuthorIgnoreCaseOrderByTitleAsc(author).size());
        return stats;
    }
}
