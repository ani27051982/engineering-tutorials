package com.tutorials.springmvc7.registrar;

import java.util.List;

import com.tutorials.springmvc7.catalog.Book;
import com.tutorials.springmvc7.nullsafety.Titles;

/**
 * A Markdown table, handy for pasting into a wiki. The heading comes from the constructor, to
 * show a {@code BeanRegistrar} passing configuration to a bean it creates.
 *
 * @author Animesh Kumar Dubey
 */
public class MarkdownExporter implements BookExporter {

    private final String heading;

    /**
     * @param heading the "# ..." line on top of the document
     */
    public MarkdownExporter(String heading) {
        this.heading = heading;
    }

    @Override
    public String format() {
        return "markdown";
    }

    @Override
    public String contentType() {
        return "text/markdown";
    }

    @Override
    public String export(List<Book> books) {
        StringBuilder md = new StringBuilder("# ").append(heading).append("\n\n");
        md.append("| Title | Author | Year |\n|---|---|---|\n");
        for (Book b : books) {
            md.append("| ").append(cell(Titles.displayTitle(b.title(), b.subtitle())))
                    .append(" | ").append(cell(b.author()))
                    .append(" | ").append(b.year()).append(" |\n");
        }
        return md.toString();
    }

    /** A pipe or a line break would end the cell or the row: escape the one, replace the other. */
    private static String cell(String text) {
        return text.replace("|", "\\|").replaceAll("\\R", " ");
    }
}
