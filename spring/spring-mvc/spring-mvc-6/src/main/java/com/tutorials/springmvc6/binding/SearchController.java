package com.tutorials.springmvc6.binding;

import com.tutorials.springmvc6.catalog.Book;
import com.tutorials.springmvc6.catalog.BookService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * {@code GET /api/books/search?q=..&years.from=..&years.to=..&sort=..}
 *
 * <p>The whole query string arrives as one {@link BookSearch} record: no
 * {@code @RequestParam} per criterion, and the criteria object can be passed around and tested
 * as a value.
 *
 * @author Animesh Kumar Dubey
 */
@RestController
public class SearchController {

    private final BookService service;

    /**
     * @param service the catalogue service
     */
    public SearchController(BookService service) {
        this.service = service;
    }

    /**
     * @param search criteria bound through the record constructor (6.1 constructor binding)
     * @return matching books in the requested order
     */
    @GetMapping("/api/books/search")
    public List<Book> search(BookSearch search) {
        return service.search(search.author(), search.years().from(), search.years().to(), search.sort());
    }
}
