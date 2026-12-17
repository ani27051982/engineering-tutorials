package com.tutorials.java18.javadocsnippets;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;
import javax.tools.DocumentationTool;
import javax.tools.ToolProvider;

/**
 * JEP 413 (Standard in Java 18, javadoc tool): the {@code @snippet} tag for code in API docs.
 *
 * <p>Before Java 18 code samples in Javadoc were written as {@code <pre>{@code ...}</pre>}.
 * That form cannot contain unbalanced braces or {@code @} at the start of a line, it is never
 * compiled or checked, and it cannot highlight or link parts of the code. {@code @snippet}
 * fixes all of that:
 * <ul>
 *   <li><b>inline snippets</b> hold the code in the comment itself, like the one below;</li>
 *   <li><b>external snippets</b> point at a real source file ({@code file=} or {@code class=})
 *       in a {@code snippet-files} folder next to the package, or on the {@code --snippet-path};
 *       that file can be compiled and tested, so the docs cannot drift from working code;</li>
 *   <li><b>markup comments</b> such as {@code // @highlight substring="..."},
 *       {@code // @replace regex=... replacement=...} or {@code // @link ...} decorate lines,
 *       and {@code // @start region=name} / {@code // @end} select part of a file.</li>
 * </ul>
 *
 * <p>An inline snippet in this very class (javadoc renders it as a code box with the word
 * "lines" highlighted):
 * {@snippet :
 * // Generate HTML for a source tree; the method returns the javadoc exit code.
 * int status = JavadocSnippets.runJavadoc(sourceDir, outputDir, "demo"); // @highlight substring="runJavadoc"
 * }
 *
 * <p>Because a snippet is about documentation output, the runnable part of this lesson
 * <em>runs the javadoc tool</em> through {@link ToolProvider#getSystemDocumentationTool()} on a
 * tiny source tree and inspects the generated HTML. {@code samples/javadoc-snippets} holds a
 * larger, reader-facing example that the integration tests document the same way.
 *
 * @author Animesh Kumar Dubey
 */
public final class JavadocSnippets {

    /** The demo source: a class whose comment uses an inline and an external (region) snippet. */
    static final String GREETER_SOURCE = String.join("\n",
            "package demo;",
            "",
            "/**",
            " * Greets people.",
            " *",
            " * Inline snippet:",
            " * {@snippet :",
            " * String text = Greeter.greet(\"Ada\"); // @highlight substring=\"greet\"",
            " * System.out.println(text);",
            " * }",
            " *",
            " * External snippet, only the region named usage:",
            " * {@snippet file=\"GreeterUsage.java\" region=\"usage\"}",
            " */",
            "public class Greeter {",
            "    /** Returns a greeting. @param name who @return the text */",
            "    public static String greet(String name) { return \"Hello, \" + name; }",
            "}",
            "");

    /** The external snippet file; only the lines between @start and @end are shown in the docs. */
    static final String USAGE_SOURCE = String.join("\n",
            "class GreeterUsage {",
            "    void setupThatIsHidden() { }",
            "    void show() {",
            "        // @start region=\"usage\"",
            "        String welcome = demo.Greeter.greet(\"Grace\");",
            "        assert welcome.startsWith(\"Hello\");",
            "        // @end",
            "    }",
            "}",
            "");

    private JavadocSnippets() {
    }

    /**
     * Runs the JDK's javadoc tool in-process (no external command needed).
     *
     * @param sourceDir root of the source tree ({@code -sourcepath})
     * @param outputDir where the HTML goes ({@code -d})
     * @param packages  packages to document
     * @return javadoc's exit code, 0 on success
     */
    public static int runJavadoc(Path sourceDir, Path outputDir, String... packages) {
        DocumentationTool javadoc = ToolProvider.getSystemDocumentationTool();
        List<String> args = new ArrayList<>(List.of(
                "-quiet", "-Xdoclint:none", "-d", outputDir.toString(), "-sourcepath", sourceDir.toString()));
        args.addAll(List.of(packages));
        // javadoc prints progress and warnings; collect them instead of cluttering the console.
        ByteArrayOutputStream log = new ByteArrayOutputStream();
        return javadoc.run(null, log, log, args.toArray(String[]::new));
    }

    /** Writes {@link #GREETER_SOURCE} and its snippet file into {@code root/demo}. */
    public static void writeDemoSources(Path root) {
        try {
            Path pkg = Files.createDirectories(root.resolve("demo"));
            Files.writeString(pkg.resolve("Greeter.java"), GREETER_SOURCE);
            // External snippets live in a "snippet-files" folder inside the package folder.
            Path snippets = Files.createDirectories(pkg.resolve("snippet-files"));
            Files.writeString(snippets.resolve("GreeterUsage.java"), USAGE_SOURCE);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Facts about one generated page, used by the demo and the tests. */
    public record PageFacts(boolean generated, boolean inlineSnippetShown, boolean regionShown,
                            boolean codeOutsideRegionHidden, boolean markupCommentsRemoved,
                            boolean highlightRendered) {
    }

    /** Reads {@code demo/Greeter.html} and checks what the {@code @snippet} tags produced. */
    public static PageFacts inspect(Path outputDir) {
        Path page = outputDir.resolve("demo").resolve("Greeter.html");
        if (!Files.exists(page)) {
            return new PageFacts(false, false, false, false, false, false);
        }
        try {
            String html = Files.readString(page);
            return new PageFacts(true,
                    // a line of the inline snippet without markup on it
                    html.contains("System.out.println(text);"),
                    // the line inside the external region
                    html.contains("assert welcome.startsWith("),
                    // a line outside the region must not be copied into the docs
                    !html.contains("setupThatIsHidden"),
                    // the "// @highlight ..." and "// @start" comments are instructions, not code
                    !html.contains("@highlight") && !html.contains("@start"),
                    // @highlight renders the substring in bold (as a styled span)
                    html.contains("<span class=\"bold\">greet</span>") || html.contains("<b>greet</b>"));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Generates the demo docs in a temp folder, returns the facts and deletes the folder. */
    public static PageFacts documentDemo() {
        try {
            Path work = Files.createTempDirectory("snippet-demo");
            try {
                Path src = work.resolve("src");
                Path out = work.resolve("out");
                writeDemoSources(src);
                int status = runJavadoc(src, out, "demo");
                if (status != 0) {
                    throw new IllegalStateException("javadoc failed with status " + status);
                }
                return inspect(out);
            } finally {
                try (Stream<Path> paths = Files.walk(work)) {
                    for (Path p : paths.sorted(Comparator.reverseOrder()).toList()) {
                        Files.deleteIfExists(p);
                    }
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Prints the walkthrough. */
    public static void demo(PrintStream out) {
        out.println("[STANDARD in Java 18, JEP 413] @snippet in Javadoc (javadoc tool feature)");
        PageFacts facts = documentDemo();
        out.println("demo/Greeter.html generated           = " + facts.generated());
        out.println("inline snippet code shown             = " + facts.inlineSnippetShown());
        out.println("external snippet region shown         = " + facts.regionShown());
        out.println("code outside the region left out      = " + facts.codeOutsideRegionHidden());
        out.println("markup comments (@highlight) removed  = " + facts.markupCommentsRemoved());
        out.println("@highlight rendered as bold           = " + facts.highlightRendered());
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
