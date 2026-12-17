package com.tutorials.springmvc6.httpinterface;

import com.tutorials.springmvc6.catalog.Book;
import com.tutorials.springmvc6.catalog.BookService;
import com.tutorials.springmvc6.catalog.BookService.SortOrder;
import org.springframework.web.bind.annotation.RestController;

import java.util.IntSummaryStatistics;
import java.util.List;

/**
 * Server-side implementation of {@link CatalogApi}.
 *
 * <p>No {@code @GetMapping} here: Spring MVC 6.1+ reads the {@code @HttpExchange} /
 * {@code @GetExchange} annotations (and the {@code @RequestParam}) from the interface.
 *
 * @author Animesh Kumar Dubey
 */
@RestController
public class CatalogApiController implements CatalogApi {

    private final BookService service;

    /**
     * @param service the catalogue service
     */
    public CatalogApiController(BookService service) {
        this.service = service;
    }

    @Override
    public CatalogSummary summary() {
        List<Book> all = service.list(null, Integer.MAX_VALUE);
        // One pass over the years for min and max (both 0 when the catalogue is empty).
        IntSummaryStatistics years = all.stream().mapToInt(Book::year).summaryStatistics();
        int authors = (int) all.stream().map(Book::author).distinct().count();
        return all.isEmpty()
                ? new CatalogSummary(0, 0, 0, 0)
                : new CatalogSummary(all.size(), authors, years.getMin(), years.getMax());
    }

    @Override
    public List<String> titles(String author) {
        return service.search(author, null, null, SortOrder.TITLE).stream().map(Book::title).toList();
    }
}
