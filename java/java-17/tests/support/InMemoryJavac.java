package support;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;

/**
 * Test helper that compiles one small source file with the running JDK's {@code javac}
 * (via {@link ToolProvider#getSystemJavaCompiler()}) and reports success plus the diagnostic codes.
 *
 * <p>Used to show compiler behaviour that cannot live in the main build: code that must NOT compile
 * (e.g. an {@code instanceof} pattern that is always true) or code whose warnings are the lesson
 * (e.g. synchronizing on a value-based class). Diagnostic <em>codes</em> such as
 * {@code compiler.err.instanceof.pattern.no.subtype} are compared instead of messages, because
 * codes are stable while message wording may change between JDK versions.
 *
 * @author Animesh Kumar Dubey
 */
public final class InMemoryJavac {

    /** Result of one compilation. */
    public static final class Result {
        /** True if javac produced class files without errors. */
        public final boolean success;
        /** Diagnostic codes, e.g. "compiler.warn.attempt.to.synchronize.on.instance.of.value.based.class". */
        public final List<String> codes;
        /** Human-readable diagnostics, for assertion messages. */
        public final String messages;

        Result(boolean success, List<String> codes, String messages) {
            this.success = success;
            this.codes = codes;
            this.messages = messages;
        }

        @Override
        public String toString() {
            return (success ? "compiled" : "failed") + " " + codes + "\n" + messages;
        }
    }

    private InMemoryJavac() {
    }

    /**
     * Writes {@code source} to {@code dir/<className>.java} and compiles it into {@code dir}.
     *
     * @param dir       a temporary directory
     * @param className public class name (file name)
     * @param source    the source code
     * @param options   extra javac options such as "--release", "17"
     * @return success flag and diagnostics
     */
    public static Result compile(Path dir, String className, String source, String... options) {
        try {
            Path file = dir.resolve(className + ".java");
            Files.write(file, source.getBytes(StandardCharsets.UTF_8));
            JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
            DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
            try (StandardJavaFileManager files = javac.getStandardFileManager(diagnostics, Locale.ROOT, StandardCharsets.UTF_8)) {
                List<String> args = new ArrayList<>(Arrays.asList(options));
                args.add("-d");
                args.add(dir.toString());
                boolean ok = javac.getTask(null, files, diagnostics, args, null,
                        files.getJavaFileObjects(file)).call();
                List<String> codes = new ArrayList<>();
                StringBuilder messages = new StringBuilder();
                for (Diagnostic<? extends JavaFileObject> d : diagnostics.getDiagnostics()) {
                    codes.add(d.getCode());
                    messages.append(d.getKind()).append(": ").append(d.getMessage(Locale.ROOT)).append('\n');
                }
                return new Result(ok, codes, messages.toString());
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
