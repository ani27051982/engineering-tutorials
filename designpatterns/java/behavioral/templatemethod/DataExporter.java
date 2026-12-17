package behavioral.templatemethod;

import java.util.ArrayList;
import java.util.List;

/**
 * The abstract class of the Template Method pattern. {@link #export(List)} is the template method:
 * it fixes the order of the steps once, for every format, and is {@code final} so no subclass can
 * reorder or skip them.
 *
 * <pre>
 * check every row's width   (before anything is written)
 * open                      fixed step
 * headerLines(columns)      hook, default none   -&gt; "header" step only if it returns lines
 * formatRow(row) per row    primitive operation  -&gt; "row:1", "row:2", ...
 * footerLines(rowCount)     hook, default none   -&gt; "footer" step only if it returns lines
 * close                     fixed step
 * </pre>
 *
 * <p>Subclasses must implement the primitive operation {@link #formatRow(List)} and may override the
 * hooks {@link #headerLines(List)} and {@link #footerLines(int)}. Behaviour matches
 * {@code templatemethod.json}.
 *
 * @author Animesh Kumar Dubey
 */
public abstract class DataExporter {

    private final List<String> columns;

    /**
     * Stores the column names.
     *
     * @param columns column names, at least one
     * @throws ExportException if {@code columns} is empty
     */
    protected DataExporter(List<String> columns) {
        if (columns == null || columns.isEmpty()) {
            throw new ExportException("at least one column is required");
        }
        this.columns = List.copyOf(columns);
    }

    /**
     * The column names, in order.
     *
     * @return an unmodifiable list
     */
    public final List<String> columns() {
        return columns;
    }

    /**
     * Runs the template. Each call starts a fresh result, so an exporter can be reused.
     *
     * @param rows rows of cells; each row must have one cell per column
     * @return the lines written and the steps that ran
     * @throws ExportException if a row's width differs from the number of columns. Every row is
     *     checked before {@code open}, so a failed export writes nothing at all.
     */
    public final ExportResult export(List<List<String>> rows) {
        for (int i = 0; i < rows.size(); i++) {
            if (rows.get(i).size() != columns.size()) {
                throw new ExportException("row " + (i + 1) + " has " + rows.get(i).size() + " cells, expected "
                        + columns.size());
            }
        }
        List<String> lines = new ArrayList<>();
        List<String> steps = new ArrayList<>();
        open(steps);
        List<String> header = headerLines(columns);
        if (!header.isEmpty()) { // an empty hook is a skipped step
            steps.add("header");
            lines.addAll(header);
        }
        for (int i = 0; i < rows.size(); i++) {
            steps.add("row:" + (i + 1));
            lines.add(formatRow(rows.get(i)));
        }
        List<String> footer = footerLines(rows.size());
        if (!footer.isEmpty()) {
            steps.add("footer");
            lines.addAll(footer);
        }
        close(steps);
        return new ExportResult(lines, steps);
    }

    // Fixed steps: a real exporter would open and close a file or stream here. They are private
    // because no format should change them.
    private void open(List<String> steps) {
        steps.add("open");
    }

    private void close(List<String> steps) {
        steps.add("close");
    }

    /**
     * Hook: lines written before the rows. The default writes nothing, so the step is skipped.
     *
     * @param columns the column names
     * @return header lines, possibly empty
     */
    protected List<String> headerLines(List<String> columns) {
        return List.of();
    }

    /**
     * Hook: lines written after the rows. The default writes nothing, so the step is skipped.
     *
     * @param rowCount number of rows exported
     * @return footer lines, possibly empty
     */
    protected List<String> footerLines(int rowCount) {
        return List.of();
    }

    /**
     * Primitive operation: one row as one output line.
     *
     * @param row the cells of one row
     * @return the formatted line
     */
    protected abstract String formatRow(List<String> row);

    /**
     * Runnable demo of the Template Method lesson: the same {@code export} skeleton (open, header,
     * rows, footer, close) runs for CSV, CSV without a header and a Markdown table; each subclass
     * only fills in its steps. Shows CSV quoting, the steps recorded, and a row of the wrong width.
     *
     * <p>Run from {@code designpatterns/java}:
     * {@code make run CLASS=behavioral.templatemethod.DataExporter}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Template Method: DataExporter ==");
        List<String> columns = List.of("name", "note");
        List<List<String>> rows = List.of(List.of("Smith, Ann", "ok"), List.of("Bob", "said \"hi\" | left"));
        for (String format : List.of("csv", "csv_no_header", "markdown")) {
            ExportResult result = DataExporters.create(format, columns).export(rows);
            System.out.println(format + " lines:");
            for (String line : result.lines()) {
                System.out.println("  " + line);
            }
            // The order of steps is fixed by the final export() method, whatever the subclass.
            System.out.println("  steps " + result.steps());
        }
        System.out.println("csv of zero rows -> " + new CsvExporter(columns).export(List.of()).lines());
        try {
            new CsvExporter(columns).export(List.of(List.of("only one cell")));
        } catch (ExportException e) {
            System.out.println("row with 1 of 2 cells -> error: " + e.getMessage());
        }
        try {
            DataExporters.create("xml", columns);
        } catch (ExportException e) {
            System.out.println("create(\"xml\") -> error: " + e.getMessage());
        }
    }
}
