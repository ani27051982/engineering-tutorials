package behavioral.templatemethod;

import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;

/**
 * A GitHub-style Markdown table: column line, {@code | --- |} separator, rows,
 * row-count footer.
 *
 * @author Animesh Kumar Dubey
 */
public final class MarkdownTableExporter extends DataExporter {

    /**
     * Creates the exporter.
     *
     * @param columns column names, at least one
     */
    public MarkdownTableExporter(List<String> columns) {
        super(columns);
    }

    /**
     * Escapes one cell so it cannot break the table: {@code |} becomes {@code \|} and a line break
     * becomes {@code <br>}.
     *
     * @param value one cell
     * @return the escaped cell
     */
    public static String markdownCell(String value) {
        return value.replace("|", "\\|").replace("\n", "<br>");
    }

    private static String line(List<String> cells) {
        return cells.stream().map(MarkdownTableExporter::markdownCell).collect(Collectors.joining(" | ", "| ", " |"));
    }

    @Override
    protected List<String> headerLines(List<String> columns) {
        return List.of(line(columns), "| " + String.join(" | ", Collections.nCopies(columns.size(), "---")) + " |");
    }

    @Override
    protected String formatRow(List<String> row) {
        return line(row);
    }

    /**
     * A blank line, then {@code _N rows_} ({@code _1 row_} for one). The blank line ends the table:
     * in GitHub Markdown a text line right under a table is read as one more row.
     *
     * @param rowCount number of rows exported
     * @return the footer lines
     */
    @Override
    protected List<String> footerLines(int rowCount) {
        return List.of("", "_" + rowCount + (rowCount == 1 ? " row_" : " rows_"));
    }
}
