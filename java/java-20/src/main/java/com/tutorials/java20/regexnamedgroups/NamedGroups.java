package com.tutorials.java20.regexnamedgroups;

import java.io.PrintStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * New in Java 20 (Standard, API): named groups are visible through {@link MatchResult}.
 *
 * <p>Named capturing groups ({@code (?<year>\d{4})}) exist since Java 7, but only the live
 * {@link Matcher} could look them up by name. A {@link MatchResult} (the immutable snapshot you
 * get from {@code Matcher.toMatchResult()} or from {@code Matcher.results()} /
 * {@code Scanner.findAll()}) could only be asked by group <em>number</em>, so code that
 * collected results lost the names. Java 20 adds:
 * <ul>
 *   <li>{@link MatchResult#group(String)}, {@link MatchResult#start(String)},
 *       {@link MatchResult#end(String)}: look a group up by name on any match result;</li>
 *   <li>{@link MatchResult#namedGroups()}, {@link Matcher#namedGroups()} and
 *       {@link Pattern#namedGroups()}: the map from group name to group number;</li>
 *   <li>{@link MatchResult#hasMatch()} / {@link Matcher#hasMatch()}: whether the result holds a
 *       successful match (instead of catching {@link IllegalStateException}).</li>
 * </ul>
 * The by-name methods are default methods on the interface: they work through
 * {@code namedGroups()}, so a custom {@code MatchResult} that does not override it throws
 * {@link UnsupportedOperationException}.
 *
 * @author Animesh Kumar Dubey
 */
public final class NamedGroups {

    /** An ISO date with three named groups. */
    public static final Pattern DATE = Pattern.compile("(?<year>\\d{4})-(?<month>\\d{2})-(?<day>\\d{2})");

    /** A {@code key=value} pair; used to show named groups in a stream of results. */
    public static final Pattern PAIR = Pattern.compile("(?<key>\\w+)=(?<value>\\w+)");

    private NamedGroups() {
    }

    /**
     * The group-name-to-number map of a pattern, sorted by name so the output is stable
     * ({@code namedGroups()} returns an unmodifiable map with no defined order).
     */
    public static Map<String, Integer> groupNumbers(Pattern pattern) {
        return new TreeMap<>(pattern.namedGroups());
    }

    /**
     * Finds the first date in {@code text} and returns the frozen {@link MatchResult}. The
     * matcher can be reused afterwards; the snapshot keeps its values and (new) its names.
     */
    public static MatchResult firstDate(String text) {
        Matcher matcher = DATE.matcher(text);
        matcher.find();
        // Snapshot: before Java 20 this object could only answer group(int).
        return matcher.toMatchResult();
    }

    /** "year/month/day" from a snapshot, read by group name (new in Java 20). */
    public static String describe(MatchResult date) {
        if (!date.hasMatch()) {
            // hasMatch() (new) is the polite question; group("year") would throw here.
            return "no date";
        }
        return date.group("year") + "/" + date.group("month") + "/" + date.group("day")
                + " at [" + date.start("year") + "," + date.end("day") + ")";
    }

    /**
     * Reads every {@code key=value} pair with {@code Matcher.results()}: each stream element is
     * a {@link MatchResult}, and since Java 20 it can be asked by group name.
     */
    public static List<String> pairs(String text) {
        List<String> found = new ArrayList<>();
        PAIR.matcher(text).results()
                .forEach(r -> found.add(r.group("key") + " -> " + r.group("value")));
        return found;
    }

    /** Asking for a name the pattern does not define is an IllegalArgumentException. */
    public static String unknownGroup() {
        MatchResult date = firstDate("2023-03-21");
        try {
            date.group("hour");
            return "found?!";
        } catch (IllegalArgumentException e) {
            return "IllegalArgumentException";
        }
    }

    /** Prints the walkthrough. */
    public static void demo(PrintStream out) {
        out.println("[STANDARD in Java 20, API] named groups on MatchResult: group/start/end(String), namedGroups(), hasMatch()");
        out.println("DATE.namedGroups() = " + groupNumbers(DATE));
        MatchResult date = firstDate("Java 20 shipped on 2023-03-21.");
        out.println("snapshot.group(\"year\") = " + date.group("year"));
        out.println("describe(snapshot) = " + describe(date));
        out.println("describe(no match) = " + describe(firstDate("no date here")));
        out.println("pairs(\"a=1, b=2, c=3\") = " + pairs("a=1, b=2, c=3"));
        out.println("group(\"hour\") -> " + unknownGroup());
        Matcher matcher = DATE.matcher("1999-12-31");
        out.println("matcher.hasMatch() before find = " + matcher.hasMatch()
                + ", after find = " + (matcher.find() && matcher.hasMatch()));
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
