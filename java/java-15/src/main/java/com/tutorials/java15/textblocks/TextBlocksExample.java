package com.tutorials.java15.textblocks;

import java.io.PrintStream;

/**
 * Text blocks (JEP 378, STANDARD in Java 15): multi-line string literals delimited by {@code """}.
 *
 * <p>Before Java 15 a snippet of JSON, SQL or HTML had to be written as a chain of
 * {@code "..." + "\n" +} pieces, which hid the real shape of the text. A text block lets the
 * source look like the text it produces. Three rules explain almost every surprise:
 * <ol>
 *   <li><b>Incidental indentation is removed.</b> The compiler finds the smallest indentation of
 *       all non-blank lines (and of the closing {@code """} line) and strips exactly that much from
 *       every line, so the block can be indented with the surrounding code.</li>
 *   <li><b>Trailing spaces are stripped</b> from every line, and line endings become {@code \n}
 *       whatever the source file used (CRLF on Windows included).</li>
 *   <li><b>Escapes are processed last</b>, so {@code \n}, {@code \t}, {@code \"} work as usual, plus
 *       two escapes added for text blocks: {@code \<line-end>} (join with the next line) and
 *       {@code \s} (a single space that survives the trailing-space stripping).</li>
 * </ol>
 * Text blocks were a preview in Java 13 (JEP 355) and 14 (JEP 368) and became standard in 15.
 *
 * @author Animesh Kumar Dubey
 */
public final class TextBlocksExample {

    private TextBlocksExample() {
    }

    /**
     * A JSON document written as a text block.
     *
     * @return the JSON text, ending with a newline because the closing delimiter sits on its own line
     */
    public static String jsonOrder() {
        // The opening """ must be followed by a line break: content starts on the next line.
        // Every content line is indented 12 spaces here and so is the closing """, so all
        // 12 spaces are "incidental" and removed; the 2 extra spaces before "id" stay.
        return """
            {
              "id": 42,
              "item": "book"
            }
            """;
    }

    /**
     * Same lines, but the closing delimiter is on the last content line.
     *
     * @return {@code "one\ntwo"} with no trailing newline
     */
    public static String noTrailingNewline() {
        // Putting """ right after the last character means the string does NOT end with \n.
        return """
            one
            two""";
    }

    /**
     * Shows how the closing delimiter controls indentation.
     *
     * @return {@code "    indented\n"}: four spaces of indentation are kept
     */
    public static String indentedByClosingDelimiter() {
        // The closing """ is 4 columns to the LEFT of the content, so the minimum indentation is
        // taken from the delimiter line and the content keeps 4 spaces. This is the official way
        // to keep leading spaces in a text block.
        return """
                indented
            """;
    }

    /**
     * The {@code \<line-end>} escape joins two source lines into one line of text.
     *
     * @return one long sentence without a line break in the middle
     */
    public static String lineContinuation() {
        // A backslash at the end of a line means "no newline here". Handy for long lines that
        // you want to wrap in the source but not in the value.
        return """
            Text blocks keep long lines readable \
            without adding a line break.""";
    }

    /**
     * The {@code \s} escape keeps a trailing space that would otherwise be stripped.
     *
     * @return {@code "red  \ngreen \n"}: each line keeps its trailing space(s)
     */
    public static String trailingSpacesKept() {
        // Trailing whitespace is stripped from each line BEFORE escapes are translated, so the
        // space produced by \s survives. "red \s" keeps the literal space too, because it is no
        // longer trailing once \s follows it. Use this for fixed-width formats.
        return """
            red \s
            green\s
            """;
    }

    /**
     * Quotes inside a text block: single and double quotes need no escaping, three quotes do.
     *
     * @return a line that contains both {@code "hi"} and a literal triple quote
     */
    public static String quotes() {
        // Only a sequence of three double quotes would end the block, so escape one of them.
        return """
            She said "hi" and typed \""" in her code.""";
    }

    /**
     * A text block used as a template together with {@link String#formatted(Object...)}.
     *
     * @param table the table name to substitute
     * @param limit the row limit to substitute
     * @return the SQL statement with both values filled in
     */
    public static String sqlQuery(String table, int limit) {
        // formatted() is the instance version of String.format, made standard in Java 15 for
        // exactly this use: a text block template followed by .formatted(...).
        return """
            SELECT id, name
            FROM %s
            WHERE active = true
            LIMIT %d""".formatted(table, limit);
    }

    /**
     * Ordinary escape sequences still work inside a text block.
     *
     * @return {@code "a\tb\nc"}: a real tab and an extra line break produced by escapes
     */
    public static String escapes() {
        return """
            a\tb\nc""";
    }

    /**
     * A text block is just a {@link String}; the compiler produces the same constant as a
     * classic literal, so the two are even the same interned object.
     *
     * @return true: the text block and the classic literal are identical (==)
     */
    public static boolean sameConstantAsClassicLiteral() {
        String classic = "line 1\nline 2\n";
        String block = """
            line 1
            line 2
            """;
        // Both are compile-time constants, so they are interned: == is true. (Never rely on ==
        // for strings in real code; this only proves that a text block is a normal literal.)
        return classic == block;
    }

    /**
     * Makes whitespace visible: every line is wrapped in {@code [ ]} and a trailing newline is
     * reported, so the demo output shows exactly what each text block contains.
     *
     * @param text any string
     * @return a printable, multi-line description of {@code text}
     */
    public static String visualize(String text) {
        StringBuilder sb = new StringBuilder();
        // split with limit -1 keeps the empty string after a final \n, which we then drop
        String[] lines = text.split("\n", -1);
        int count = text.endsWith("\n") ? lines.length - 1 : lines.length;
        for (int i = 0; i < count; i++) {
            sb.append("  [").append(lines[i].replace("\t", "<TAB>")).append("]\n");
        }
        sb.append("  ends with newline: ").append(text.endsWith("\n")).append('\n');
        return sb.toString();
    }

    /**
     * Prints a deterministic walkthrough of every rule.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Text blocks (JEP 378, standard in Java 15) ==");
        out.println("jsonOrder():");
        out.print(visualize(jsonOrder()));
        out.println("noTrailingNewline():");
        out.print(visualize(noTrailingNewline()));
        out.println("indentedByClosingDelimiter():");
        out.print(visualize(indentedByClosingDelimiter()));
        out.println("lineContinuation():");
        out.print(visualize(lineContinuation()));
        out.println("trailingSpacesKept():");
        out.print(visualize(trailingSpacesKept()));
        out.println("quotes():");
        out.print(visualize(quotes()));
        out.println("sqlQuery(\"customers\", 10):");
        out.print(visualize(sqlQuery("customers", 10)));
        out.println("escapes():");
        out.print(visualize(escapes()));
        out.println("text block == classic literal: " + sameConstantAsClassicLiteral());
    }

    /**
     * Runs the demo on the console.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        demo(System.out);
    }
}
