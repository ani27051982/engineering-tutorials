package com.tutorials.springmvc7.registrar;

import java.util.List;
import java.util.stream.Collectors;

import com.tutorials.springmvc7.catalog.Book;

/**
 * RFC 4180 CSV: one header line, then one line per book. Fields containing a comma, a quote or a
 * line break (CR or LF) are quoted, and quotes are doubled.
 *
 * @author Animesh Kumar Dubey
 */
public class CsvExporter implements BookExporter {

    @Override
    public String format() {
        return "csv";
    }

    @Override
    public String contentType() {
        return "text/csv";
    }

    @Override
    public String export(List<Book> books) {
        String rows = books.stream()
                .map(b -> String.join(",", String.valueOf(b.id()), b.isbn(), quote(b.title()), quote(b.author()),
                        String.valueOf(b.year())))
                .collect(Collectors.joining("\n"));
        return "id,isbn,title,author,year\n" + rows + "\n";
    }

    /** Quotes a field only when CSV requires it. */
    private static String quote(String field) {
        if (field.contains(",") || field.contains("\"") || field.contains("\n")
                || field.contains("\r")) {
            return "\"" + field.replace("\"", "\"\"") + "\"";
        }
        return field;
    }
}
