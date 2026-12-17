package com.tutorials.springmvc7.httpservice;

import java.util.List;

import com.tutorials.springmvc7.catalog.Genre;
import com.tutorials.springmvc7.versioning.BookV2;

/**
 * A client-side service built only on the two generated HTTP clients: it calls two endpoints
 * of two different groups and combines the answers.
 *
 * <p>Note that nothing in this class knows about HTTP, base URLs or version headers: that is the
 * point of declarative clients.
 *
 * @author Animesh Kumar Dubey
 */
public class CatalogDigest {

    private final CatalogClient catalog;
    private final OpsClient ops;

    /**
     * @param catalog catalogue API client ("catalog" group)
     * @param ops     operations API client ("ops" group)
     */
    public CatalogDigest(CatalogClient catalog, OpsClient ops) {
        this.catalog = catalog;
        this.ops = ops;
    }

    /**
     * One-line summary such as "5 books (3 software); newest: Effective Java (2018)".
     *
     * @return the summary
     */
    public String summary() {
        StatsController.CatalogStats stats = ops.stats();
        List<BookV2> books = catalog.list();
        // Newest = highest publication year; the first such book wins on ties (stable order by id).
        BookV2 newest = books.stream()
                .reduce((a, b) -> b.year() > a.year() ? b : a)
                .orElseThrow(() -> new IllegalStateException("the catalogue is empty"));
        return "%d books (%d software); newest: %s (%d)".formatted(
                stats.books(), stats.count(Genre.SOFTWARE), newest.title(), newest.year());
    }
}
