package com.tutorials.java14.textblocks;

import java.io.PrintStream;

/**
 * Text blocks, SECOND PREVIEW (JEP 368, Java 14). Compile and run with {@code --enable-preview}
 * on JDK 14 exactly.
 *
 * <p>Everything from the first preview (Java 13, JEP 355) is unchanged: a text block opens with
 * three double quotes and a line break, line endings become {@code \n}, incidental indentation
 * and trailing spaces are stripped, escapes are translated last. JEP 368 adds two new escape
 * sequences that answer the two most common complaints:
 * <ul>
 *   <li><b>{@code \<line-terminator>}</b> (a backslash at the very end of a line): joins the line
 *       with the next one, so a long single-line string can be wrapped in the source without
 *       getting newlines in the value.</li>
 *   <li><b>{@code \s}</b>: a single space (U+0020). Because escapes are translated after trailing
 *       spaces are stripped, {@code \s} at the end of a line keeps the spaces before it too, which
 *       is how fixed-width lines keep their padding.</li>
 * </ul>
 * ({@code \s} also works in ordinary string literals; {@code \<line-terminator>} only makes sense in
 * a text block.)
 *
 * <p>Status: Preview (JEP 368, 2nd preview in Java 14; standard in 15 (JEP 378)).
 *
 * @author Animesh Kumar Dubey
 */
public final class TextBlocksSecondPreviewExample {

    private TextBlocksSecondPreviewExample() {
    }

    /** A long sentence wrapped in the source with {@code \<newline>}: the value is one line. */
    public static String longLine() {
        return """
            Text blocks in Java 14 can wrap a long line \
            without adding a newline to the value.""";
    }

    /** Fixed-width lines: {@code \s} at the end keeps every line exactly 8 characters wide. */
    public static String fixedWidth() {
        return """
            red    \s
            green  \s
            blue   \s
            """;
    }

    /** A JSON template, as in Java 13, still works unchanged. */
    public static String json(String name) {
        return """
            {"name": "%s"}
            """.replace("%s", name); // String.formatted exists too, but is deprecated for removal in 14
    }

    /** Shows invisible characters, for the demo. */
    static String visible(String s) {
        return s.replace(" \n", "<SP>\n").replace("\n", "\\n");
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("[PREVIEW in Java 14, JEP 368] text blocks (2nd preview): new escapes \\<newline> and \\s");
        out.println("longLine() = " + longLine());
        out.println("longLine() contains a newline: " + longLine().contains("\n"));
        out.println("fixedWidth() = " + visible(fixedWidth()));
        for (String line : fixedWidth().split("\n")) {
            out.println("  [" + line + "] width " + line.length());
        }
        out.print("json(\"Java 14\") = " + json("Java 14"));
        out.println("\\s in an ordinary literal: [" + "a\sb" + "]");
    }

    /** Runs the demo on the console: {@code java --enable-preview -cp target/classes ...}. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
