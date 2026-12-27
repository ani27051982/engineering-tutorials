package com.tutorials.java9.streams;

import java.io.PrintStream;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/**
 * Stream API additions in Java 9 (Standard; part of the core-library updates, no JEP of their own):
 * {@code takeWhile}, {@code dropWhile}, the three-argument {@code Stream.iterate},
 * {@code Stream.ofNullable}, and the collectors {@code Collectors.filtering} and
 * {@code Collectors.flatMapping}.
 *
 * <ul>
 *   <li>{@code takeWhile(p)}: take elements <em>while</em> the predicate holds, stop at the first
 *       failure. Unlike {@code filter}, later matching elements are NOT included.</li>
 *   <li>{@code dropWhile(p)}: the complement: skip the leading run that matches, keep the rest.</li>
 *   <li>{@code iterate(seed, hasNext, next)}: a stream version of the classic
 *       {@code for (i = seed; hasNext(i); i = next(i))} loop; finite without {@code limit}.</li>
 *   <li>{@code ofNullable(x)}: a stream of one element, or empty for null, handy inside
 *       {@code flatMap}.</li>
 *   <li>{@code filtering}/{@code flatMapping}: filter or flatten <em>inside</em> a
 *       {@code groupingBy}, so groups with no matching elements still appear (with an empty value),
 *       which a filter before the grouping cannot do.</li>
 * </ul>
 * On an <em>unordered</em> stream (e.g. from a {@code HashSet}) takeWhile may keep, and dropWhile may
 * drop, any subset of the matching elements, so use them on ordered streams.
 *
 * @author Animesh Kumar Dubey
 */
public final class StreamAdditionsExample {

    private StreamAdditionsExample() {
    }

    /**
     * takeWhile on a sorted list of temperatures.
     *
     * @param readings readings in time order
     * @return the leading readings below 30
     */
    public static List<Integer> takeWhileBelow30(List<Integer> readings) {
        return readings.stream().takeWhile(t -> t < 30).collect(Collectors.toList());
    }

    /**
     * filter keeps every match, wherever it appears; contrast with takeWhile.
     *
     * @param readings readings in time order
     * @return all readings below 30
     */
    public static List<Integer> filterBelow30(List<Integer> readings) {
        return readings.stream().filter(t -> t < 30).collect(Collectors.toList());
    }

    /**
     * dropWhile skips a leading header block.
     *
     * @param lines file lines
     * @return the lines after the leading comment lines
     */
    public static List<String> skipLeadingComments(List<String> lines) {
        return lines.stream().dropWhile(l -> l.startsWith("#")).collect(Collectors.toList());
    }

    /**
     * Three-argument iterate: powers of two below a limit, no limit() needed.
     *
     * @param below the exclusive upper bound
     * @return 1, 2, 4, ... below the bound
     */
    public static List<Integer> powersOfTwoBelow(int below) {
        return Stream.iterate(1, x -> x < below, x -> x * 2).collect(Collectors.toList());
    }

    /**
     * IntStream got the same iterate overload.
     *
     * @param from start
     * @param to exclusive end
     * @param step step
     * @return the arithmetic sequence
     */
    public static int[] range(int from, int to, int step) {
        return IntStream.iterate(from, i -> i < to, i -> i + step).toArray();
    }

    /**
     * ofNullable lets flatMap drop nulls without an explicit filter.
     *
     * @param ids user ids
     * @param emails lookup table; some users have no e-mail
     * @return the e-mails that exist, in id order
     */
    public static List<String> knownEmails(List<Integer> ids, Map<Integer, String> emails) {
        return ids.stream().flatMap(id -> Stream.ofNullable(emails.get(id))).collect(Collectors.toList());
    }

    /**
     * Collectors.filtering keeps empty groups; filter-before-groupingBy loses them.
     *
     * @param orders "customer:amount" strings
     * @return big orders (amount &gt; 100) per customer, using filtering
     */
    public static Map<String, List<Integer>> bigOrdersPerCustomer(List<String> orders) {
        return orders.stream().collect(Collectors.groupingBy(o -> o.split(":")[0], TreeMap::new,
                Collectors.mapping(o -> Integer.parseInt(o.split(":")[1]),
                        Collectors.filtering(amount -> amount > 100, Collectors.toList()))));
    }

    /**
     * The Java 8 way for comparison: filtering first drops customers without big orders entirely.
     *
     * @param orders "customer:amount" strings
     * @return big orders per customer, customers with none missing
     */
    public static Map<String, List<Integer>> bigOrdersFilterFirst(List<String> orders) {
        return orders.stream().filter(o -> Integer.parseInt(o.split(":")[1]) > 100)
                .collect(Collectors.groupingBy(o -> o.split(":")[0], TreeMap::new,
                        Collectors.mapping(o -> Integer.parseInt(o.split(":")[1]), Collectors.toList())));
    }

    /**
     * Collectors.flatMapping flattens a collection per element inside a grouping.
     *
     * @param posts "author:tag1,tag2" strings
     * @return the distinct tags each author used, sorted
     */
    public static Map<String, Set<String>> tagsPerAuthor(List<String> posts) {
        return posts.stream().collect(Collectors.groupingBy(p -> p.split(":")[0], TreeMap::new,
                Collectors.flatMapping(p -> Stream.of(p.split(":")[1].split(",")),
                        Collectors.toCollection(TreeSet::new))));
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("== Stream additions (Standard in Java 9) ==");
        List<Integer> temps = List.of(21, 24, 29, 31, 27, 22);
        out.println("readings " + temps);
        out.println("takeWhile(t < 30) = " + takeWhileBelow30(temps) + "   filter(t < 30) = " + filterBelow30(temps));
        out.println("dropWhile(comment) = " + skipLeadingComments(List.of("# header", "# v1", "data 1", "# inline", "data 2")));
        out.println("iterate(1, x < 100, x * 2) = " + powersOfTwoBelow(100));
        out.println("IntStream.iterate(0, i < 10, i + 3) = " + java.util.Arrays.toString(range(0, 10, 3)));
        out.println("ofNullable in flatMap = " + knownEmails(List.of(1, 2, 3), Map.of(1, "a@x.org", 3, "c@x.org")));
        List<String> orders = List.of("ann:50", "bob:150", "ann:30", "cy:500", "bob:20");
        out.println("filtering inside groupingBy = " + bigOrdersPerCustomer(orders));
        out.println("filter before groupingBy    = " + bigOrdersFilterFirst(orders));
        out.println("flatMapping tags = " + tagsPerAuthor(List.of("ann:java,jvm", "bob:go", "ann:jvm,gc")));
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
