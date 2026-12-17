package support;

import java.io.IOException;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;

/**
 * Test helper: compiles source files with the JDK's own compiler ({@code javax.tools}), the same
 * javac that Maven uses, so the integration tests can show compile-time rules (an ambiguous
 * module import, a compact source file) for real instead of describing them.
 *
 * @author Animesh Kumar Dubey
 */
public final class SourceCompiler {

    private SourceCompiler() {
    }

    /**
     * Outcome of one javac run.
     *
     * @param success true if javac returned 0
     * @param diagnostics everything javac printed (errors and warnings)
     */
    public record Outcome(boolean success, String diagnostics) {
    }

    /**
     * Compiles files into {@code outputDir}.
     *
     * @param outputDir where class files go (created if missing)
     * @param options extra javac options, e.g. {@code ["--release", "25"]}
     * @param sources the .java files
     * @return success flag and diagnostics
     */
    public static Outcome compile(Path outputDir, List<String> options, Path... sources) {
        JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
        StringWriter diagnostics = new StringWriter();
        try {
            Files.createDirectories(outputDir);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        // getTask with a Writer collects the diagnostics as readable text for assertions.
        var fileManager = javac.getStandardFileManager(null, null, null);
        var units = fileManager.getJavaFileObjects(sources);
        List<String> taskOptions = new ArrayList<>(options);
        taskOptions.add("-d");
        taskOptions.add(outputDir.toString());
        boolean ok = javac.getTask(diagnostics, fileManager, null, taskOptions, null, units).call();
        return new Outcome(ok, diagnostics.toString());
    }
}
