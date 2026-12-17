package com.tutorials.java9.apiadditions;

import java.io.PrintStream;
import java.util.List;
import java.util.Locale;
import java.util.Scanner;
import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Regex and Scanner additions in Java 9 (Standard): {@code Matcher.results()},
 * {@code Matcher.replaceAll(Function)}, {@code Matcher.replaceFirst(Function)},
 * {@code Matcher.appendReplacement(StringBuilder, ...)}, {@code Scanner.findAll} and
 * {@code Scanner.tokens()}.
 *
 * <ul>
 *   <li>{@code results()}: a stream of every match ({@link MatchResult}), replacing the
 *       {@code while (m.find())} loop.</li>
 *   <li>{@code replaceAll(match -> ...)}: compute each replacement from the match, e.g. upper-case
 *       it or look it up in a map. Before Java 9 that needed appendReplacement/appendTail.</li>
 *   <li>{@code Scanner.tokens()} and {@code findAll(pattern)}: streams over a Scanner.</li>
 * </ul>
 * Beware: a String returned from the replacement function is still parsed for {@code $1} and
 * {@code \} escapes; wrap literal text with {@code Matcher.quoteReplacement}.
 *
 * @author Animesh Kumar Dubey
 */
public final class TextAdditionsExample {

    private TextAdditionsExample() {
    }

    private static final Pattern NUMBER = Pattern.compile("\\d+");
    private static final Pattern VARIABLE = Pattern.compile("\\$\\{(\\w+)}");

    /**
     * All numbers in a text, as ints.
     *
     * @param text the text
     * @return the numbers in order
     */
    public static List<Integer> numbers(String text) {
        return NUMBER.matcher(text).results().map(MatchResult::group).map(Integer::parseInt).collect(Collectors.toList());
    }

    /**
     * Positions of matches: MatchResult also carries start and end.
     *
     * @param text the text
     * @return "start-end" spans of the numbers
     */
    public static List<String> spans(String text) {
        return NUMBER.matcher(text).results().map(r -> r.start() + "-" + r.end()).collect(Collectors.toList());
    }

    /**
     * Template expansion with replaceAll(Function).
     *
     * @param template text with ${name} placeholders
     * @param values variable values; unknown names are left as "?name?"
     * @return the expanded text
     */
    public static String expand(String template, java.util.Map<String, String> values) {
        Matcher m = VARIABLE.matcher(template);
        // quoteReplacement: a value such as "$5" must not be read as a group reference.
        return m.replaceAll(r -> Matcher.quoteReplacement(values.getOrDefault(r.group(1), "?" + r.group(1) + "?")));
    }

    /**
     * Doubles every number in the text.
     *
     * @param text the text
     * @return the text with each number doubled
     */
    public static String doubleNumbers(String text) {
        return NUMBER.matcher(text).replaceAll(r -> String.valueOf(2 * Integer.parseInt(r.group())));
    }

    /**
     * Scanner.tokens: a stream of whitespace-separated tokens.
     *
     * @param text the text
     * @return the tokens, upper-cased
     */
    public static List<String> tokens(String text) {
        try (Scanner sc = new Scanner(text)) {
            return sc.tokens().map(t -> t.toUpperCase(Locale.ROOT)).collect(Collectors.toList());
        }
    }

    /**
     * Scanner.findAll: matches of a pattern anywhere in the input, ignoring delimiters.
     *
     * @param text the text
     * @return all e-mail-like words
     */
    public static List<String> emails(String text) {
        try (Scanner sc = new Scanner(text)) {
            return sc.findAll("[\\w.]+@[\\w.]+\\w").map(MatchResult::group).collect(Collectors.toList());
        }
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("== Regex and Scanner additions (Standard in Java 9) ==");
        String text = "Order 66 shipped 3 items to bay 12";
        out.println("results(): " + numbers(text) + " spans " + spans(text));
        out.println("replaceAll(fn): " + doubleNumbers(text));
        out.println("template: " + expand("Hi ${name}, you owe ${amount} (${missing})", java.util.Map.of("name", "Ada", "amount", "$5")));
        out.println("Scanner.tokens(): " + tokens("  java   nine\nscanner "));
        out.println("Scanner.findAll(): " + emails("mail ada@example.org or bob.smith@test.io today"));
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
