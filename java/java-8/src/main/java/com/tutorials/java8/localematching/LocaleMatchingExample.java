package com.tutorials.java8.localematching;

import java.io.PrintStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Locale;

/**
 * BCP 47 locale matching (JEP 128, Standard in Java 8).
 *
 * <p>A web browser sends {@code Accept-Language: fr-CH, fr;q=0.9, en;q=0.8, *;q=0.5}. The server
 * has a fixed set of translations and must pick the best ones. RFC 4647 defines the algorithms,
 * and Java 8 implements them:
 * <ul>
 *   <li>{@link Locale.LanguageRange#parse(String)}: parses the header, including q-weights, into
 *       a priority list.</li>
 *   <li>{@link Locale#filter(List, Collection)}: <em>filtering</em> returns all supported locales
 *       that match any range, best first (good for "show every matching document").</li>
 *   <li>{@link Locale#lookup(List, Collection)}: <em>lookup</em> returns the single best locale,
 *       falling back from {@code fr-CH} to {@code fr} (good for "pick one translation"). It only
 *       shortens the request: {@code fr} does not find a supported {@code fr-FR}.</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public final class LocaleMatchingExample {

    private LocaleMatchingExample() {
    }

    /** Translations our application ships. */
    public static final List<Locale> SUPPORTED = Arrays.asList(
            Locale.forLanguageTag("en-US"),
            Locale.forLanguageTag("en-GB"),
            Locale.forLanguageTag("fr-FR"),
            Locale.forLanguageTag("de-DE"));

    /**
     * Parses an Accept-Language header into weighted ranges.
     *
     * @param header the header value
     * @return "range;q=weight" entries in priority order
     */
    public static List<String> parse(String header) {
        List<String> out = new ArrayList<>();
        for (Locale.LanguageRange r : Locale.LanguageRange.parse(header)) {
            out.add(r.getRange() + ";q=" + r.getWeight());
        }
        return out;
    }

    /**
     * Filtering: all supported locales that match, as language tags.
     *
     * @param header the Accept-Language header
     * @return matching tags, best first
     */
    public static List<String> filter(String header) {
        List<String> out = new ArrayList<>();
        for (Locale l : Locale.filter(Locale.LanguageRange.parse(header), SUPPORTED)) {
            out.add(l.toLanguageTag());
        }
        return out;
    }

    /**
     * Lookup: the single best supported locale, or "none".
     *
     * @param header the Accept-Language header
     * @return the best tag
     */
    public static String lookup(String header) {
        Locale best = Locale.lookup(Locale.LanguageRange.parse(header), SUPPORTED);
        return best == null ? "none" : best.toLanguageTag();
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("== BCP 47 locale matching (JEP 128, Standard in Java 8) ==");
        out.println("supported: [en-US, en-GB, fr-FR, de-DE]");
        String header = "fr-CH,fr;q=0.9,en;q=0.8";
        out.println("parse(\"" + header + "\") = " + parse(header));
        out.println("filter = " + filter(header));
        out.println("filter(\"en\") = " + filter("en"));
        out.println("lookup(\"en-GB,en;q=0.5\") = " + lookup("en-GB,en;q=0.5"));
        out.println("lookup(\"ja,ko;q=0.5\") = " + lookup("ja,ko;q=0.5"));
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
