package com.tutorials.springmvc6.httpinterface;

/**
 * Aggregate numbers about the catalogue, exchanged by {@link CatalogApi}.
 *
 * @param books      number of books
 * @param authors    number of distinct authors
 * @param oldestYear earliest publication year (0 when empty)
 * @param newestYear latest publication year (0 when empty)
 * @author Animesh Kumar Dubey
 */
public record CatalogSummary(int books, int authors, int oldestYear, int newestYear) {
}
