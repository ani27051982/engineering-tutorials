package support;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.ToolProvider;

/**
 * Test helper that compiles a Java source held in a String with the JDK's own compiler
 * ({@code javax.tools.ToolProvider.getSystemJavaCompiler()}).
 *
 * <p>Language rules are best taught by showing what does NOT compile. Tests hand this helper a
 * small snippet (for example a lambda that mixes {@code var} and an inferred parameter) and
 * assert on the compiler's error messages, exactly as {@code javac} would print them.
 *
 * @author Animesh Kumar Dubey
 */
public final class InMemoryCompiler {

    private InMemoryCompiler() {
    }

    /** A source file whose content comes from a String instead of the disk. */
    private static final class StringSource extends SimpleJavaFileObject {
        private final String code;

        StringSource(String className, String code) {
            super(URI.create("string:///" + className.replace('.', '/') + Kind.SOURCE.extension), Kind.SOURCE);
            this.code = code;
        }

        @Override
        public CharSequence getCharContent(boolean ignoreEncodingErrors) {
            return code;
        }
    }

    /**
     * Compiles one class and returns the error messages (empty list = it compiled).
     *
     * @param className  fully qualified name of the public class in {@code source}
     * @param source     the complete compilation unit
     * @param options    extra javac options, e.g. {@code --release 11}
     */
    public static List<String> errors(String className, String source, String... options) {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
        Path out;
        try {
            out = Files.createTempDirectory("inmemory-javac");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        List<String> args = new ArrayList<>(List.of("-d", out.toString(), "-proc:none"));
        args.addAll(List.of(options));
        boolean ok;
        try {
            ok = compiler.getTask(null, null, diagnostics, args, null,
                    List.of(new StringSource(className, source))).call();
        } finally {
            deleteTree(out); // the class files are not needed, only the diagnostics
        }
        List<String> errors = diagnostics.getDiagnostics().stream()
                .filter(d -> d.getKind() == Diagnostic.Kind.ERROR)
                .map(d -> d.getMessage(Locale.ROOT))
                .collect(Collectors.toList());
        if (!ok && errors.isEmpty()) {
            errors.add("compilation failed without an error diagnostic");
        }
        return errors;
    }

    /** Deletes a directory tree, deepest entries first. */
    private static void deleteTree(Path dir) {
        try (java.util.stream.Stream<Path> walk = Files.walk(dir)) {
            walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
