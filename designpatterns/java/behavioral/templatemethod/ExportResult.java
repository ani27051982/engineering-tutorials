package behavioral.templatemethod;

import java.util.List;

/**
 * What one {@link DataExporter#export(List)} call produced.
 *
 * @param lines the output lines, in order
 * @param steps the template steps that ran, in order ({@code open}, {@code header}, {@code row:1}, ...)
 *
 * @author Animesh Kumar Dubey
 */
public record ExportResult(List<String> lines, List<String> steps) {

    /**
     * Copies both lists so the result cannot change after it is returned.
     *
     * @param lines output lines
     * @param steps steps that ran
     */
    public ExportResult {
        lines = List.copyOf(lines);
        steps = List.copyOf(steps);
    }
}
