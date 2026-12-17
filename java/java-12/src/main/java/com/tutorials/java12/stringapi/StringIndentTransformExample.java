package com.tutorials.java12.stringapi;

import java.io.PrintStream;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * {@code String.indent(int)} and {@code String.transform(Function)}, new in Java 12.
 *
 * <ul>
 *   <li>{@code indent(n)} splits the string into lines (like {@code lines()}), adds {@code n}
 *       spaces to the start of each line when {@code n > 0}, removes up to {@code -n} leading
 *       whitespace characters when {@code n < 0}, and then joins the lines with {@code \n},
 *       <b>always adding a final line terminator</b>. {@code indent(0)} therefore only
 *       normalises line endings.</li>
 *   <li>{@code transform(f)} simply returns {@code f.apply(this)}. It lets you keep a left-to-right
 *       chain of calls even when one step is your own method instead of a String method:
 *       {@code raw.strip().transform(Slug::of).toUpperCase()}.</li>
 * </ul>
 *
 * <p>Status: Standard (new API in Java 12).
 *
 * @author Animesh Kumar Dubey
 */
public final class StringIndentTransformExample {

    private StringIndentTransformExample() {
    }

    /** Indents (n &gt; 0) or outdents (n &lt; 0) every line. */
    public static String indent(String text, int n) {
        return text.indent(n);
    }

    /**
     * Nests a block of text under a heading, e.g. for a simple YAML-like or log output.
     *
     * <p>{@code indent} already ends the block with a newline, so no extra "\n" is needed.
     */
    public static String section(String heading, String body) {
        return heading + ":\n" + body.indent(2);
    }

    /** Turns a title into a URL slug; a "home-made" step used with {@code transform}. */
    public static String slug(String title) {
        return title.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("(^-|-$)", "");
    }

    /** {@code transform} keeps one fluent chain: strip, then our own slug function, then a prefix. */
    public static String url(String title) {
        return title.strip()
                .transform(StringIndentTransformExample::slug)
                .transform(s -> "/posts/" + s);
    }

    /** {@code transform} can also change the type: here String to Integer. */
    public static int wordCount(String text) {
        Function<String, Integer> counter = s -> s.isBlank() ? 0 : s.strip().split("\\s+").length;
        return text.transform(counter);
    }

    /** Applies a list of transformations in order (a tiny text pipeline). */
    public static String pipeline(String text, List<Function<String, String>> steps) {
        String result = text;
        for (Function<String, String> step : steps) {
            result = result.transform(step);
        }
        return result;
    }

    /** Shows line breaks in demo output. */
    static String visible(String s) {
        return s.replace("\r", "\\r").replace("\n", "\\n");
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("[STANDARD in Java 12] String.indent and String.transform");
        out.println("\"a\\nb\".indent(2)       = \"" + visible(indent("a\nb", 2)) + "\"");
        out.println("\"    a\\n  b\".indent(-2) = \"" + visible(indent("    a\n  b", -2)) + "\"");
        out.println("\"a\\r\\nb\".indent(0)     = \"" + visible(indent("a\r\nb", 0)) + "\" (endings normalised, final \\n added)");
        out.print(section("server", "host: localhost\nport: 8080"));
        out.println("url(\"  Java 12: What's New?  \") = " + url("  Java 12: What's New?  "));
        out.println("wordCount(\" one two  three \") = " + wordCount(" one two  three "));
        out.println("pipeline = " + pipeline("  Hello  ", List.of(String::strip, s -> s.toUpperCase(Locale.ROOT), s -> s + "!")));
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
