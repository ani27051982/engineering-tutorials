package com.tutorials.springmvc7.registrar;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

import com.tutorials.springmvc7.catalog.BookService;

/**
 * Looks exporters up by format name and runs them on the whole catalogue.
 *
 * <p>Created by {@link ExportersRegistrar}, which also hands it every registered exporter.
 *
 * @author Animesh Kumar Dubey
 */
public class ExportService {

    private final BookService books;

    /** Exporters by format; TreeMap so {@link #formats()} is alphabetical. */
    private final Map<String, BookExporter> exporters = new TreeMap<>();

    /**
     * @param books     catalogue service
     * @param exporters the available exporters
     */
    public ExportService(BookService books, List<BookExporter> exporters) {
        this.books = books;
        exporters.forEach(e -> this.exporters.put(e.format(), e));
    }

    /** @return the available format names, alphabetical */
    public List<String> formats() {
        return List.copyOf(exporters.keySet());
    }

    /**
     * @param format a format name such as "csv"
     * @return the exporter, or empty for an unknown format
     */
    public Optional<BookExporter> exporter(String format) {
        return Optional.ofNullable(exporters.get(format));
    }

    /**
     * @param exporter the exporter to run
     * @return the whole catalogue in that format
     */
    public String export(BookExporter exporter) {
        return exporter.export(books.all());
    }
}
