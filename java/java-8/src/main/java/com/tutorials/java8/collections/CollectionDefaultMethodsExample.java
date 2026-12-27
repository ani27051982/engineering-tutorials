package com.tutorials.java8.collections;

import java.io.PrintStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * New default methods on {@code Map}, {@code Collection}, {@code List}, {@code Iterable} and
 * {@code Iterator} (JEP 109 "Enhance Core Libraries with Lambda", Standard in Java 8).
 *
 * <p>These were added as <em>default</em> methods, so every existing collection class got them
 * for free. They replace common get-check-put sequences that were verbose and, on concurrent maps,
 * racy:
 * <pre>
 *   // Java 7                                   // Java 8
 *   List&lt;String&gt; l = map.get(k);             map.computeIfAbsent(k, x -&gt; new ArrayList&lt;&gt;()).add(v);
 *   if (l == null) { l = new ArrayList&lt;&gt;(); map.put(k, l); }
 *   l.add(v);
 * </pre>
 * Watch the null rules: in {@code compute*} and {@code merge}, a function that returns
 * {@code null} <em>removes</em> the entry (or does not add one).
 *
 * @author Animesh Kumar Dubey
 */
public final class CollectionDefaultMethodsExample {

    private CollectionDefaultMethodsExample() {
    }

    /**
     * getOrDefault: a default value without a null check.
     *
     * @param stock stock levels
     * @param item the item to look up
     * @return the stock level, 0 if the item is unknown
     */
    public static int stockOf(Map<String, Integer> stock, String item) {
        return stock.getOrDefault(item, 0);
    }

    /**
     * computeIfAbsent builds a multimap (key to list of values) in one line per element.
     *
     * @param words the words
     * @return words grouped by first letter, sorted by letter
     */
    public static Map<Character, List<String>> groupByFirstLetter(List<String> words) {
        Map<Character, List<String>> index = new TreeMap<>();
        for (String w : words) {
            // The function only runs when the key is missing; it creates the list exactly once.
            index.computeIfAbsent(w.charAt(0), k -> new ArrayList<>()).add(w);
        }
        return index;
    }

    /**
     * merge: insert the value if absent, otherwise combine old and new. Perfect for counting.
     *
     * @param words the words
     * @return word frequencies, sorted by word
     */
    public static Map<String, Integer> wordCount(List<String> words) {
        Map<String, Integer> counts = new TreeMap<>();
        for (String w : words) {
            counts.merge(w, 1, Integer::sum);
        }
        return counts;
    }

    /**
     * merge returning null removes the key: here, consuming stock until it reaches zero. An item
     * that is not in stock is left alone.
     *
     * @param stock stock levels (modified)
     * @param item the item to take
     * @return the stock map after the change
     */
    public static Map<String, Integer> takeOne(Map<String, Integer> stock, String item) {
        // For an absent key merge stores the given value without calling the function, so without
        // this check, taking an item that is out of stock would put 1 of it in stock.
        if (stock.containsKey(item)) {
            // When the result would be 0 we return null, and merge deletes the entry.
            stock.merge(item, 1, (old, one) -> old - one == 0 ? null : old - one);
        }
        return stock;
    }

    /**
     * computeIfPresent and compute.
     *
     * @return a log of the map after each call
     */
    public static List<String> computeVariants() {
        Map<String, Integer> m = new TreeMap<>();
        m.put("a", 1);
        List<String> log = new ArrayList<>();
        m.computeIfPresent("a", (k, v) -> v + 10); // present -> updated
        m.computeIfPresent("b", (k, v) -> v + 10); // absent -> nothing happens
        log.add("computeIfPresent: " + m);
        m.compute("b", (k, v) -> v == null ? 1 : v + 1); // compute sees null for absent keys
        m.compute("b", (k, v) -> v == null ? 1 : v + 1);
        log.add("compute twice on b: " + m);
        m.compute("a", (k, v) -> null); // returning null removes
        log.add("compute -> null removes a: " + m);
        return log;
    }

    /**
     * putIfAbsent, conditional remove(key, value) and replace(key, old, new).
     *
     * @return a log of the results
     */
    public static List<String> conditionalUpdates() {
        Map<String, String> m = new TreeMap<>();
        List<String> log = new ArrayList<>();
        log.add("putIfAbsent new -> " + m.putIfAbsent("k", "v1") + " " + m);
        log.add("putIfAbsent again -> " + m.putIfAbsent("k", "v2") + " " + m);
        log.add("replace(k, wrong, x) -> " + m.replace("k", "wrong", "x") + " " + m);
        log.add("replace(k, v1, v3) -> " + m.replace("k", "v1", "v3") + " " + m);
        log.add("remove(k, v1) -> " + m.remove("k", "v1") + " " + m);
        log.add("remove(k, v3) -> " + m.remove("k", "v3") + " " + m);
        return log;
    }

    /**
     * Map.forEach and Map.replaceAll take a BiConsumer / BiFunction of key and value.
     *
     * @param prices prices in cents (modified: 10% increase)
     * @return "key=value" lines after the increase
     */
    public static List<String> raiseAllPrices(Map<String, Integer> prices) {
        prices.replaceAll((item, cents) -> cents + cents / 10);
        List<String> lines = new ArrayList<>();
        prices.forEach((item, cents) -> lines.add(item + "=" + cents));
        return lines;
    }

    /**
     * Collection.removeIf, List.replaceAll, List.sort and Iterator.forEachRemaining.
     *
     * @param input the starting numbers (not modified)
     * @return a log of the list after each step
     */
    public static List<String> listMethods(List<Integer> input) {
        List<Integer> list = new ArrayList<>(input);
        List<String> log = new ArrayList<>();
        list.removeIf(n -> n % 2 == 0); // no Iterator.remove() dance any more
        log.add("removeIf(even): " + list);
        list.replaceAll(n -> n * n);
        log.add("replaceAll(square): " + list);
        list.sort(null); // null comparator = natural order; List.sort is new in Java 8
        log.add("sort(natural): " + list);
        Iterator<Integer> it = list.iterator();
        it.next(); // skip the first element
        StringBuilder rest = new StringBuilder();
        it.forEachRemaining(n -> rest.append(n).append(' '));
        log.add("forEachRemaining after first: " + rest.toString().trim());
        return log;
    }

    /**
     * removeIf on a fixed-size list (Arrays.asList) throws, because it cannot shrink.
     *
     * @return the exception type name, or "none"
     */
    public static String removeIfOnFixedSizeList() {
        List<Integer> fixed = Arrays.asList(1, 2, 3);
        try {
            fixed.removeIf(n -> n == 2);
            return "none";
        } catch (UnsupportedOperationException e) {
            return "UnsupportedOperationException";
        }
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("== Map / Collection default methods (JEP 109, Standard in Java 8) ==");
        Map<String, Integer> stock = new TreeMap<>();
        stock.put("pen", 2);
        out.println("getOrDefault pen=" + stockOf(stock, "pen") + ", ink=" + stockOf(stock, "ink"));
        out.println("computeIfAbsent multimap: "
                + groupByFirstLetter(Arrays.asList("apple", "avocado", "banana", "blueberry", "cherry")));
        out.println("merge word count: " + wordCount(Arrays.asList("to", "be", "or", "not", "to", "be")));
        out.println("merge take pen: " + takeOne(stock, "pen"));
        out.println("merge take pen again (reaches 0, removed): " + takeOne(stock, "pen"));
        for (String line : computeVariants()) {
            out.println(line);
        }
        for (String line : conditionalUpdates()) {
            out.println(line);
        }
        Map<String, Integer> prices = new TreeMap<>();
        prices.put("book", 1000);
        prices.put("pen", 150);
        out.println("replaceAll +10%: " + raiseAllPrices(prices));
        for (String line : listMethods(Arrays.asList(5, 2, 3, 8, 1))) {
            out.println(line);
        }
        out.println("removeIf on Arrays.asList: " + removeIfOnFixedSizeList());
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
