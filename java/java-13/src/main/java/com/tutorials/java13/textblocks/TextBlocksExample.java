package com.tutorials.java13.textblocks;

import java.io.PrintStream;

/**
 * Text blocks, FIRST PREVIEW (JEP 355, Java 13). Compile and run with {@code --enable-preview}
 * on JDK 13 exactly.
 *
 * <p>A text block is a multi-line string literal that starts with three double quotes followed by
 * a line break, and ends with three double quotes. It removes the noise of
 * {@code "line\n" + "line\n"} concatenations for JSON, SQL, HTML or any embedded text. The
 * compiler processes the content in three steps:
 * <ol>
 *   <li><b>Line terminators</b> are normalised to {@code \n} (whatever the source file uses).</li>
 *   <li><b>Incidental white space</b> is removed: the common leading indentation of all lines,
 *       counting the line of the closing delimiter, is stripped, and trailing spaces on each line
 *       are removed. Indentation beyond that common prefix (essential white space) is kept.</li>
 *   <li><b>Escape sequences</b> ({@code \n}, {@code \t}, {@code \"}, {@code \\}...) are
 *       interpreted last, so an escaped {@code \n} is a real newline that the stripping step did
 *       not see.</li>
 * </ol>
 * Where the closing delimiter sits matters: on its own line the string ends with {@code \n};
 * right after the last character it does not; moved left it shifts the indentation baseline.
 *
 * <p>In Java 13 there is no escape to keep trailing spaces or to join lines: {@code \s} and
 * {@code \<line-terminator>} only arrive in the second preview (Java 14). Use
 * {@code \040} (octal for a space) to keep a trailing space in Java 13.
 *
 * <p>Status: Preview (JEP 355, 1st preview in Java 13; 2nd preview in 14; standard in 15).
 *
 * @author Animesh Kumar Dubey
 */
public final class TextBlocksExample {

    private TextBlocksExample() {
    }

    /** A JSON document: no escaped quotes, no "+", ends with a newline (closing delimiter on its own line). */
    public static String json() {
        return """
            {
              "name": "Java 13",
              "preview": ["text blocks", "switch expressions"]
            }
            """;
    }

    /** The same JSON written the old way, to show they are equal strings. */
    public static String jsonOldStyle() {
        return "{\n"
                + "  \"name\": \"Java 13\",\n"
                + "  \"preview\": [\"text blocks\", \"switch expressions\"]\n"
                + "}\n";
    }

    /** SQL with the closing delimiter right after the text: no trailing newline. */
    public static String sql() {
        return """
            SELECT id, name
            FROM customers
            WHERE country = 'IN'""";
    }

    /**
     * Closing delimiter moved two columns LEFT of the content: the baseline moves too, so every
     * line keeps two extra spaces of indentation.
     */
    public static String indentedByDelimiter() {
        return """
              first
              second
            """;
    }

    /** Escapes still work and are applied after indentation stripping. */
    public static String withEscapes() {
        return """
            tab:\there
            quote: \"""
            octal space at end:\040
            """;
    }

    /** An empty text block (the opening line break is required, so this is the shortest form). */
    public static String empty() {
        return """
            """;
    }

    /** Shows invisible characters, for the demo. */
    static String visible(String s) {
        return s.replace("\t", "<TAB>").replace(" \n", "<SP>\n").replace("\n", "\\n");
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("[PREVIEW in Java 13, JEP 355] text blocks (1st preview)");
        out.print(json());
        out.println("json() equals the old concatenation: " + json().equals(jsonOldStyle()));
        out.println("sql() = " + visible(sql()));
        out.println("indentedByDelimiter() = " + visible(indentedByDelimiter()));
        out.println("withEscapes() = " + visible(withEscapes()));
        out.println("empty().isEmpty() = " + empty().isEmpty());
        out.println("text blocks are ordinary Strings: " + json().getClass().getSimpleName()
                + ", interned like literals: " + (sql() == sql()));
    }

    /** Runs the demo on the console: {@code java --enable-preview -cp target/classes ...}. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
