package unit.behavioral.templatemethod;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import behavioral.templatemethod.CsvExporter;
import behavioral.templatemethod.DataExporter;
import behavioral.templatemethod.DataExporters;
import behavioral.templatemethod.ExportException;
import behavioral.templatemethod.ExportResult;
import behavioral.templatemethod.MarkdownTableExporter;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for DataExporter.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class DataExporterTest {

    /** A format added in the test: it only fills in the primitive operation. */
    private static final class TsvExporter extends DataExporter {
        TsvExporter(List<String> columns) {
            super(columns);
        }

        @Override
        protected String formatRow(List<String> row) {
            return String.join("\t", row);
        }
    }

    @Test
    void csvWritesHeaderThenRowsInTemplateOrder() {
        ExportResult result = new CsvExporter(List.of("sku", "qty")).export(List.of(List.of("A1", "3"), List.of("B2", "10")));
        assertEquals(List.of("sku,qty", "A1,3", "B2,10"), result.lines());
        assertEquals(List.of("open", "header", "row:1", "row:2", "close"), result.steps());
    }

    @Test
    void csvWithoutHeaderSkipsTheHookStep() {
        ExportResult result = new CsvExporter(List.of("a"), false).export(List.of(List.of("1")));
        assertEquals(List.of("1"), result.lines());
        assertEquals(List.of("open", "row:1", "close"), result.steps());
    }

    @Test
    void csvFieldQuoting() {
        assertEquals("plain", CsvExporter.csvField("plain"));
        assertEquals("", CsvExporter.csvField(""));
        assertEquals(" padded ", CsvExporter.csvField(" padded "));
        assertEquals("\"a,b\"", CsvExporter.csvField("a,b"));
        assertEquals("\"say \"\"hi\"\"\"", CsvExporter.csvField("say \"hi\""));
        assertEquals("\"two\nlines\"", CsvExporter.csvField("two\nlines"));
        assertEquals("\"cr\rhere\"", CsvExporter.csvField("cr\rhere"));
    }

    @Test
    void csvHeaderIsQuotedLikeARow() {
        assertEquals(List.of("\"last, first\""), new CsvExporter(List.of("last, first")).export(List.of()).lines());
    }

    @Test
    void markdownHeaderSeparatorRowsAndFooter() {
        ExportResult result = new MarkdownTableExporter(List.of("item", "price"))
                .export(List.of(List.of("Pen", "150"), List.of("Ink", "99")));
        assertEquals(List.of("| item | price |", "| --- | --- |", "| Pen | 150 |", "| Ink | 99 |", "", "_2 rows_"),
                result.lines());
        assertEquals(List.of("open", "header", "row:1", "row:2", "footer", "close"), result.steps());
    }

    @Test
    void markdownFooterIsSingularForOneRowAndPluralForZero() {
        assertEquals("_1 row_", new MarkdownTableExporter(List.of("x")).export(List.of(List.of("1"))).lines().get(4));
        assertEquals("_0 rows_", new MarkdownTableExporter(List.of("x")).export(List.of()).lines().get(3));
    }

    @Test
    void markdownCellEscapesPipeAndLineBreak() {
        assertEquals("a\\|b<br>c", MarkdownTableExporter.markdownCell("a|b\nc"));
    }

    @Test
    void exporterCanBeReusedAndEachExportStartsFresh() {
        CsvExporter exporter = new CsvExporter(List.of("a"));
        assertEquals(List.of("a", "1", "2"), exporter.export(List.of(List.of("1"), List.of("2"))).lines());
        ExportResult second = exporter.export(List.of(List.of("3")));
        assertEquals(List.of("a", "3"), second.lines());
        assertEquals(List.of("open", "header", "row:1", "close"), second.steps());
    }

    @Test
    void rowWidthMismatchThrowsAndNamesTheRow() {
        ExportException e = assertThrows(ExportException.class,
                () -> new CsvExporter(List.of("a", "b")).export(List.of(List.of("1", "2"), List.of("3"))));
        assertTrue(e.getMessage().contains("row 2"), e.getMessage());
    }

    @Test
    void emptyColumnsAndUnknownFormatAreErrors() {
        assertThrows(ExportException.class, () -> new CsvExporter(List.of()));
        assertThrows(ExportException.class, () -> DataExporters.create("xml", List.of("a")));
    }

    @Test
    void factoryMapsFormatNames() {
        assertInstanceOf(CsvExporter.class, DataExporters.create("csv", List.of("a")));
        assertEquals(List.of("1"), DataExporters.create("csv_no_header", List.of("a")).export(List.of(List.of("1"))).lines());
        assertInstanceOf(MarkdownTableExporter.class, DataExporters.create("markdown", List.of("a")));
    }

    @Test
    void aNewFormatOnlyFillsInTheSteps() {
        ExportResult result = new TsvExporter(List.of("a", "b")).export(List.of(List.of("1", "2")));
        assertEquals(List.of("1\t2"), result.lines()); // default hooks: no header, no footer
        assertEquals(List.of("open", "row:1", "close"), result.steps());
    }

    @Test
    void resultListsAreImmutable() {
        ExportResult result = new CsvExporter(List.of("a")).export(List.of());
        assertThrows(UnsupportedOperationException.class, () -> result.lines().add("x"));
    }
}
