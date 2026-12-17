package behavioral.templatemethod;

import java.util.List;
import java.util.stream.Collectors;

/**
 * Comma-separated values (RFC 4180 quoting) with an optional header line and no
 * footer.
 *
 * @author Animesh Kumar Dubey
 */
public final class CsvExporter extends DataExporter {

    private final boolean includeHeader;

    /**
     * Creates a CSV exporter that writes a header line.
     *
     * @param columns column names, at least one
     */
    public CsvExporter(List<String> columns) {
        this(columns, true);
    }

    /**
     * Creates a CSV exporter.
     *
     * @param columns column names, at least one
     * @param includeHeader false makes the header hook return nothing (the step is skipped)
     */
    public CsvExporter(List<String> columns, boolean includeHeader) {
        super(columns);
        this.includeHeader = includeHeader;
    }

    /**
     * Quotes a value that contains a comma, a double quote, CR or LF, doubling the quotes inside:
     * {@code say "hi"} becomes {@code "say ""hi"""}. Anything else is written as is.
     *
     * @param value one cell
     * @return the CSV field
     */
    public static String csvField(String value) {
        if (value.indexOf(',') >= 0 || value.indexOf('"') >= 0 || value.indexOf('\r') >= 0
                || value.indexOf('\n') >= 0) {
            return '"' + value.replace("\"", "\"\"") + '"';
        }
        return value;
    }

    @Override
    protected List<String> headerLines(List<String> columns) {
        return includeHeader ? List.of(formatRow(columns)) : List.of();
    }

    @Override
    protected String formatRow(List<String> row) {
        return row.stream().map(CsvExporter::csvField).collect(Collectors.joining(","));
    }
}
