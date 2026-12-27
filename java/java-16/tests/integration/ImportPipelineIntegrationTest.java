package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.tutorials.java16.sealedclasses.SealedClassesExample;
import com.tutorials.java16.sealedclasses.SealedClassesExample.Failure;
import com.tutorials.java16.sealedclasses.SealedClassesExample.Ok;
import com.tutorials.java16.sealedclasses.SealedClassesExample.ParseResult;
import com.tutorials.java16.sealedclasses.SealedClassesExample.Warning;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Integration scenario: a CSV import that uses Java 16's features together. Records hold the rows
 * and the report, sealed results (preview) describe each parsed field, {@code instanceof}
 * patterns pick them apart, and {@code mapMulti} + {@code toList()} turn one line into zero or
 * more stock entries.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class ImportPipelineIntegrationTest {

    /** One imported stock entry. */
    record Entry(String sku, int quantity) {
    }

    /** What the import produced. */
    record Report(List<Entry> entries, List<String> warnings, List<String> errors) {
        Report {
            entries = List.copyOf(entries);
            warnings = List.copyOf(warnings);
            errors = List.copyOf(errors);
        }
    }

    static Report importCsv(List<String> lines, List<String> warnings, List<String> errors) {
        // The lambda also writes to two plain lists. That is safe only because this stream is
        // sequential; with parallel() the lists would need locking and would lose the line order.
        List<Entry> entries = lines.stream()
                .<Entry>mapMulti((line, downstream) -> {
                    String[] cells = line.split(",", -1);
                    if (cells.length != 2) {
                        errors.add("bad line: " + line);
                        return; // emit nothing for this line
                    }
                    ParseResult quantity = SealedClassesExample.parse(cells[1]);
                    if (quantity instanceof Ok ok) {
                        downstream.accept(new Entry(cells[0], ok.value()));
                    } else if (quantity instanceof Warning w) {
                        warnings.add(cells[0] + ": " + w.message());
                        downstream.accept(new Entry(cells[0], w.value()));
                    } else if (quantity instanceof Failure f) {
                        errors.add(cells[0] + ": " + f.error());
                    }
                })
                .toList();
        return new Report(entries, warnings, errors);
    }

    @Test
    void importsGoodLinesAndReportsTheRest() {
        Report report = importCsv(List.of("A-1,5", "B-2, 7", "C-3,x", "broken", "A-1,2"),
                new java.util.ArrayList<>(), new java.util.ArrayList<>());
        assertEquals(List.of(new Entry("A-1", 5), new Entry("B-2", 7), new Entry("A-1", 2)), report.entries());
        assertEquals(List.of("B-2: stripped spaces"), report.warnings());
        assertEquals(List.of("C-3: not a number: x", "bad line: broken"), report.errors());
    }

    @Test
    void totalsPerSkuInSortedOrder() {
        Report report = importCsv(List.of("b,1", "a,2", "b,3"), new java.util.ArrayList<>(), new java.util.ArrayList<>());
        Map<String, Integer> totals = new TreeMap<>();
        for (Entry e : report.entries()) {
            totals.merge(e.sku(), e.quantity(), Integer::sum);
        }
        assertEquals("{a=2, b=4}", totals.toString());
    }

    @Test
    void emptyInputGivesEmptyReport() {
        Report report = importCsv(List.of(), new java.util.ArrayList<>(), new java.util.ArrayList<>());
        assertEquals(new Report(List.of(), List.of(), List.of()), report);
    }
}
