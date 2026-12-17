package com.tutorials.springmvc5.cors;

import com.tutorials.springmvc5.catalog.BookService;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Public catalogue statistics that any website may embed.
 *
 * <p>{@link CrossOrigin} on the controller is the per-endpoint alternative to the global rules
 * in {@link CorsPolicy}. Spring combines both: here {@code origins = "*"} widens the global
 * pattern so every origin may read the stats (no credentials, so the wildcard is allowed).
 *
 * @author Animesh Kumar Dubey
 */
@RestController
@CrossOrigin(origins = "*", allowCredentials = "false")
public class StatsController {

    private final BookService service;

    /**
     * @param service the catalogue service
     */
    public StatsController(BookService service) {
        this.service = service;
    }

    /**
     * {@code GET /api/stats}
     *
     * @return number of books and authors; a LinkedHashMap keeps the key order in the JSON
     */
    @GetMapping("/api/stats")
    public Map<String, Object> stats() {
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("books", service.bookCount());
        stats.put("authors", service.authorCount());
        return stats;
    }
}
