package com.tutorials.java23.markdowndoc;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.tools.DocumentationTool;
import javax.tools.ToolProvider;

/// Markdown documentation comments (JEP 467, **standard in Java 23**): write Javadoc in
/// Markdown, in comments that start with three slashes (`///`), instead of HTML inside `/** */`.
///
/// This very class is documented that way. Compare the two styles:
///
/// | Classic `/** ... */`               | Markdown `///`              |
/// |------------------------------------|-----------------------------|
/// | `<p>` between paragraphs           | a blank `///` line          |
/// | `<ul><li>item</li></ul>`           | `- item`                    |
/// | `{@code x}`                        | `` `x` ``                   |
/// | `<b>bold</b>`, `<i>it</i>`         | `**bold**`, `_it_`          |
/// | `{@link String#strip()}`           | `[String#strip()]`          |
/// | `<pre>{@code ...}</pre>`           | a fenced code block         |
///
/// Why it matters:
///
/// - HTML in comments is hard to read in the source, which is where most people read docs;
/// - Markdown is what developers already write in READMEs and issues;
/// - block tags such as `@param`, `@return`, `@throws` and `@author` still work.
///
/// Mistakes to avoid: a `///` comment must sit directly before the declaration (javac's new
/// `-Xlint:dangling-doc-comments` reports one that does not), and you cannot mix `///` lines with a
/// `/** */` comment for the same element.
///
/// The real check is `MarkdownJavadocIntegrationTest`: it runs the `javadoc` tool (via
/// [ToolProvider#getSystemDocumentationTool()]) on the sample sources in `samples/markdowndoc` and
/// asserts on the generated HTML. This class builds the tool arguments and runs it.
///
/// @author Animesh Kumar Dubey
public final class MarkdownDocExample {

    /// Root of the sample source tree that uses Markdown comments.
    public static final Path SAMPLES = Path.of("samples", "markdowndoc");

    /// Package documented by the sample.
    public static final String SAMPLE_PACKAGE = "com.example.geometry";

    private MarkdownDocExample() {
    }

    /// Builds the `javadoc` arguments that document [#SAMPLE_PACKAGE] into `outputDir`.
    ///
    /// @param sourceRoot root of the source tree, e.g. [#SAMPLES]
    /// @param outputDir  where the HTML goes
    /// @return the argument list, ready for [DocumentationTool#run]
    public static List<String> javadocArguments(Path sourceRoot, Path outputDir) {
        List<String> args = new ArrayList<>();
        args.add("-quiet");                    // only warnings and errors
        args.add("-d");
        args.add(outputDir.toString());
        args.add("-sourcepath");
        args.add(sourceRoot.toString());
        args.add("-author");                   // render the @author tag
        args.add(SAMPLE_PACKAGE);
        return args;
    }

    /// Result of one `javadoc` run: exit code plus everything it printed.
    ///
    /// @param exitCode 0 on success
    /// @param output   the tool's messages
    public record JavadocRun(int exitCode, String output) {
    }

    /// Runs the JDK's `javadoc` in-process (no child JVM) on the sample tree.
    ///
    /// @param sourceRoot root of the sources to document
    /// @param outputDir  output folder for the HTML
    /// @return the exit code and messages
    /// @throws IllegalStateException if this runtime has no documentation tool (a JRE, not a JDK)
    public static JavadocRun runJavadoc(Path sourceRoot, Path outputDir) {
        DocumentationTool javadoc = ToolProvider.getSystemDocumentationTool();
        if (javadoc == null) {
            throw new IllegalStateException("no javadoc tool: run on a full JDK");
        }
        ByteArrayOutputStream messages = new ByteArrayOutputStream();
        PrintStream stream = new PrintStream(messages, true, StandardCharsets.UTF_8);
        // Tool.run(in, out, err, args...): both streams go to the same buffer.
        int code = javadoc.run(null, stream, stream, javadocArguments(sourceRoot, outputDir).toArray(String[]::new));
        return new JavadocRun(code, messages.toString(StandardCharsets.UTF_8));
    }

    /// A Markdown comment as it would appear in source, for the demo output.
    ///
    /// @return the lines of a small example comment
    public static List<String> sampleComment() {
        return List.of(
                "/// Returns the area of this circle, **π r²**.",
                "///",
                "/// - uses [Math#PI]",
                "/// - never negative",
                "///",
                "/// @return the area");
    }

    /// Prints the walkthrough; it does not run javadoc (that is the integration test's job).
    ///
    /// @param out where to print
    public static void demo(PrintStream out) {
        out.println("== Markdown documentation comments (standard in Java 23, JEP 467) ==");
        sampleComment().forEach(out::println);
        out.println("javadoc " + String.join(" ", javadocArguments(SAMPLES, Path.of("target", "markdown-docs")))
                .replace('\\', '/'));
        out.println("block tags still work: @param @return @throws @author @see");
    }

    /// Runs the demo on the console.
    ///
    /// @param args unused
    public static void main(String[] args) {
        demo(System.out);
    }
}
