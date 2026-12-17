package behavioral.templatemethod;

import java.util.List;

/**
 * Creates exporters by format name, for configuration and for the shared
 * fixture.
 *
 * @author Animesh Kumar Dubey
 */
public final class DataExporters {

    private DataExporters() {
    }

    /**
     * Creates an exporter.
     *
     * @param format {@code csv}, {@code csv_no_header} or {@code markdown}
     * @param columns column names, at least one
     * @return the exporter
     * @throws ExportException for an unknown format or empty columns
     */
    public static DataExporter create(String format, List<String> columns) {
        return switch (format) {
            case "csv" -> new CsvExporter(columns);
            case "csv_no_header" -> new CsvExporter(columns, false);
            case "markdown" -> new MarkdownTableExporter(columns);
            default -> throw new ExportException("unknown export format: " + format);
        };
    }
}
