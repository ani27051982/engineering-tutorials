package com.tutorials.java9.projectcoin;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/**
 * Milling Project Coin (JEP 213, Standard in Java 9): five small language tweaks.
 *
 * <ol>
 *   <li><strong>try-with-resources on effectively final variables</strong>: a resource declared
 *       before the {@code try} can be listed as {@code try (in)} instead of
 *       {@code try (InputStream in2 = in)}.</li>
 *   <li><strong>Diamond with anonymous classes</strong>: {@code new Comparator<>() { ... }} now
 *       compiles when the inferred type is denotable.</li>
 *   <li><strong>{@code @SafeVarargs} on private instance methods</strong> (Java 7 allowed it only on
 *       static, final methods and constructors).</li>
 *   <li><strong>Underscore is no longer an identifier</strong>: {@code int _ = 1;} is a compile error
 *       (it was a warning in Java 8), reserving {@code _} for future use (it became the unnamed
 *       variable in Java 22). The integration suite compiles such code and checks the error.</li>
 *   <li><strong>Private interface methods</strong>: see the {@code interfaceprivatemethods} package.</li>
 * </ol>
 *
 * @author Animesh Kumar Dubey
 */
public final class ProjectCoinExample {

    private ProjectCoinExample() {
    }

    /** A resource that records when it is closed, to make try-with-resources observable. */
    public static final class TrackedResource implements AutoCloseable {
        private final String name;
        private final List<String> events;

        /**
         * Creates the resource.
         *
         * @param name its name
         * @param events shared event log
         */
        public TrackedResource(String name, List<String> events) {
            this.name = name;
            this.events = events;
            events.add("open " + name);
        }

        /**
         * Simulates work.
         *
         * @return a line describing the use
         */
        public String use() {
            events.add("use " + name);
            return name;
        }

        @Override
        public void close() {
            events.add("close " + name);
        }
    }

    /**
     * Java 9 try-with-resources: the resources are created earlier (e.g. passed in, or built by a
     * factory) and only <em>named</em> in the try header. They must be final or effectively final.
     * Closing happens in reverse order, just like before.
     *
     * @return the event log
     */
    public static List<String> tryWithExistingResources() {
        List<String> events = new ArrayList<>();
        TrackedResource first = new TrackedResource("first", events);
        TrackedResource second = new TrackedResource("second", events);
        try (first; second) { // Java 8 needed: try (TrackedResource f = first; TrackedResource s = second)
            first.use();
            second.use();
        }
        return events;
    }

    /**
     * The same rule with a real InputStream.
     *
     * @param in a stream the caller opened; this method closes it
     * @return the text read
     * @throws IOException if reading fails
     */
    public static String readAndClose(InputStream in) throws IOException {
        try (in) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8); // readAllBytes is Java 9 too
        }
    }

    /**
     * Diamond with an anonymous class: Java 8 forced {@code new Comparator<String>() {...}}.
     *
     * @param words words to sort
     * @return words sorted by their last character
     */
    public static List<String> sortByLastChar(List<String> words) {
        Comparator<String> byLast = new Comparator<>() { // diamond on an anonymous class: Java 9+
            @Override
            public int compare(String a, String b) {
                return Character.compare(a.charAt(a.length() - 1), b.charAt(b.length() - 1));
            }
        };
        List<String> copy = new ArrayList<>(words);
        copy.sort(byLast);
        return copy;
    }

    /** Instance holder to show @SafeVarargs on a private instance method. */
    private static final class Joiner {
        /**
         * Private instance methods can be annotated with @SafeVarargs since Java 9 (they cannot be
         * overridden, so the compiler can trust the annotation).
         */
        @SafeVarargs
        private final <T> String joinAll(List<? extends T>... lists) {
            List<T> all = new ArrayList<>();
            for (List<? extends T> l : lists) {
                all.addAll(l);
            }
            return all.toString();
        }

        /** Same but without final: allowed for private methods from Java 9 on. */
        @SafeVarargs
        private <T> int countAll(List<? extends T>... lists) {
            int n = 0;
            for (List<? extends T> l : lists) {
                n += l.size();
            }
            return n;
        }
    }

    /**
     * Calls the @SafeVarargs private methods with generic varargs (no unchecked warning at the call).
     *
     * @return the joined lists and their total size
     */
    public static String safeVarargs() {
        Joiner j = new Joiner();
        return j.joinAll(Arrays.asList(1, 2), Arrays.asList(3)) + " count=" + j.countAll(Arrays.asList("a"), Arrays.asList("b", "c"));
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("== Milling Project Coin (JEP 213, Standard in Java 9) ==");
        out.println("try (first; second): " + tryWithExistingResources());
        try {
            out.println("try (in) read: " + readAndClose(new ByteArrayInputStream("coin".getBytes(StandardCharsets.UTF_8))));
        } catch (IOException e) {
            out.println("unexpected: " + e);
        }
        out.println("diamond + anonymous class sort by last char: " + sortByLastChar(Arrays.asList("java", "kotlin", "scala", "groovy")));
        out.println("@SafeVarargs private methods: " + safeVarargs());
        out.println("'_' as identifier: compile error since Java 9 (see CompilerChecksIntegrationTest)");
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
