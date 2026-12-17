package com.tutorials.java13.textblockapi;

import java.io.PrintStream;

/**
 * The three {@code String} methods added alongside text blocks in Java 13:
 * {@code stripIndent()}, {@code translateEscapes()} and {@code formatted(Object...)}.
 *
 * <p>They do at run time what the compiler does to a text block at compile time, which is useful
 * for text that comes from a file or a database rather than a literal:
 * <ul>
 *   <li>{@code stripIndent()}: removes incidental indentation and trailing spaces from every line,
 *       with the text-block algorithm (the last line counts if it is blank).</li>
 *   <li>{@code translateEscapes()}: turns escape sequences written as characters ({@code \}
 *       followed by {@code n}) into the real characters (a newline).</li>
 *   <li>{@code formatted(args)}: {@code String.format(this, args)} written as an instance method,
 *       so it reads well at the end of a text block.</li>
 * </ul>
 *
 * <p>Status in Java 13: they are ordinary public methods, but marked
 * {@code @Deprecated(forRemoval = true, since = "13")} because they belong to a preview feature
 * and could have changed with it. This class does not use text-block syntax, so it compiles
 * without {@code --enable-preview}; the removal warnings are suppressed on purpose. Java 15 made
 * the three methods permanent (no longer deprecated).
 *
 * @author Animesh Kumar Dubey
 */
public final class TextBlockStringMethodsExample {

    private TextBlockStringMethodsExample() {
    }

    /** Removes the common indentation (here 4 spaces) and trailing spaces. */
    @SuppressWarnings("removal") // String.stripIndent is deprecated for removal in Java 13 (preview-associated API)
    public static String stripIndent(String text) {
        return text.stripIndent();
    }

    /**
     * Interprets escape sequences that are written out as characters.
     *
     * @throws IllegalArgumentException for an invalid escape such as {@code \q}
     */
    @SuppressWarnings("removal") // String.translateEscapes is deprecated for removal in Java 13
    public static String translateEscapes(String text) {
        return text.translateEscapes();
    }

    /** {@code "Hello %s".formatted("Ada")} is the same as {@code String.format("Hello %s", "Ada")}. */
    @SuppressWarnings("removal") // String.formatted is deprecated for removal in Java 13
    public static String formatted(String template, Object... args) {
        return template.formatted(args);
    }

    /** Shows invisible characters, for the demo. */
    static String visible(String s) {
        return s.replace("\t", "<TAB>").replace("\n", "\\n");
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("[Java 13 API, deprecated for removal until 15] String.stripIndent / translateEscapes / formatted");
        String indented = "    <ul>\n      <li>one</li>   \n    </ul>\n    ";
        out.println("stripIndent: " + visible(stripIndent(indented)));
        // The text holds a backslash followed by 't', 'n' and the octal escape 101 ('A').
        // Unicode escapes are NOT handled by translateEscapes (javac processes them much earlier).
        String raw = "col1\\tcol2\\nnext line, octal \\101 is A";
        out.println("raw text:         " + raw);
        out.println("translateEscapes: " + visible(translateEscapes(raw)));
        // formatted uses the default locale, like String.format: %d and %s print the same
        // everywhere, while %f would print "12,5" on a German machine, so the demo avoids it.
        out.println("formatted: " + formatted("%s has %d previews (%d%% language features)", "Java 13", 2, 100));
        try {
            translateEscapes("bad \\q escape");
        } catch (IllegalArgumentException e) {
            out.println("translateEscapes(\"\\q\") -> IllegalArgumentException");
        }
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
