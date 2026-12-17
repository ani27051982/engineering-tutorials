package com.tutorials.springmvc7.query;

import java.util.List;

import com.tutorials.springmvc7.catalog.BookService;
import com.tutorials.springmvc7.versioning.BookV2;

import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;

/**
 * Search with the HTTP {@code QUERY} method (RFC 10008), supported by Spring Framework 7.1.
 *
 * <p>There is no {@code @QueryMapping} shortcut (yet); use
 * {@code @RequestMapping(method = RequestMethod.QUERY)}. The DispatcherServlet passes QUERY
 * requests to the handler mappings like any other method, and a GET to the same URL is answered
 * with 405 Method Not Allowed (the {@code Allow} header lists QUERY).
 *
 * <p>Try it: {@code curl -X QUERY -H 'Content-Type: application/json'
 * -d '{"genre":"software"}' localhost:8080/api/search}
 *
 * @author Animesh Kumar Dubey
 */
@RestController
public class SearchController {

    private final BookService books;

    /**
     * @param books the catalogue service
     */
    public SearchController(BookService books) {
        this.books = books;
    }

    /**
     * @param query the criteria from the request body
     * @return matching books
     */
    @RequestMapping(path = "/api/search", method = RequestMethod.QUERY,
            consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public SearchResult search(@RequestBody BookQuery query) {
        List<BookV2> found = books.find(query.toPredicate(), query.effectiveLimit()).stream()
                .map(BookV2::from)
                .toList();
        return new SearchResult(found.size(), found);
    }
}
