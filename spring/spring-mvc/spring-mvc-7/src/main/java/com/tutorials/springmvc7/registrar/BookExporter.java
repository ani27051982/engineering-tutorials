package com.tutorials.springmvc7.registrar;

import java.util.List;

import com.tutorials.springmvc7.catalog.Book;

/**
 * Turns the catalogue into a downloadable document. Implementations are registered as beans by
 * {@link ExportersRegistrar}, not by annotations.
 *
 * @author Animesh Kumar Dubey
 */
public interface BookExporter {

    /** @return short format name used in the URL, e.g. "csv" */
    String format();

    /** @return the Content-Type of the produced document */
    String contentType();

    /**
     * @param books the books to export, in order
     * @return the document text
     */
    String export(List<Book> books);
}
