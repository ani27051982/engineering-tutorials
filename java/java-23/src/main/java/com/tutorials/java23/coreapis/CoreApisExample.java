package com.tutorials.java23.coreapis;

import java.io.PrintStream;
import java.text.NumberFormat;
import java.text.ParseException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.random.RandomGenerator;
import java.util.random.RandomGeneratorFactory;

/**
 * Smaller library changes in Java 23.
 *
 * <ul>
 *   <li>{@link Instant#until(Instant)} returns a {@link Duration} directly, instead of
 *       {@code Duration.between(a, b)} or {@code a.until(b, ChronoUnit.X)} (a long in one unit);</li>
 *   <li>the module {@code jdk.random} is gone: all random-number algorithms
 *       ({@code L64X128MixRandom}, {@code Xoshiro256PlusPlus}, ...) moved into {@code java.base},
 *       so they are available even in a minimal jlink image;</li>
 *   <li>{@code RandomGeneratorFactory.create(seed)} now throws {@link UnsupportedOperationException}
 *       for algorithms that cannot be seeded, instead of silently ignoring the seed;</li>
 *   <li>{@link NumberFormat#setStrict(boolean)} / {@code isStrict()}: strict parsing. The old
 *       lenient parser stops at the first character it cannot use and returns what it has, so
 *       {@code "1,234abc"} parses as 1234 and {@code "12,34"} (a misplaced grouping separator)
 *       also "works". A strict format rejects both with a {@link ParseException};</li>
 *   <li>{@code Thread.suspend/resume} and {@code ThreadGroup.suspend/resume/stop} were removed
 *       (see {@code BehaviourRegressionTest});</li>
 *   <li>{@code java.io.Console} gained {@code Locale}-aware {@code format}, {@code printf},
 *       {@code readLine} and {@code readPassword} overloads (not demonstrated: they need a terminal).</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public final class CoreApisExample {

    private CoreApisExample() {
    }

    /**
     * Elapsed time between two instants with the new one-argument {@code until}.
     *
     * @param start start instant
     * @param end end instant
     * @return the duration (negative if end is before start)
     */
    public static Duration elapsed(Instant start, Instant end) {
        return start.until(end);
    }

    /**
     * Checks which named algorithms are available from {@code java.base}.
     *
     * @param names algorithm names
     * @return "name=true/false" for each
     */
    public static List<String> algorithmsAvailable(List<String> names) {
        return names.stream().map(name -> {
            try {
                RandomGenerator.of(name);
                return name + "=true";
            } catch (IllegalArgumentException e) {
                return name + "=false";
            }
        }).toList();
    }

    /**
     * Draws a reproducible number from a seeded algorithm.
     *
     * @param algorithm algorithm name
     * @param seed the seed
     * @return the first int in [0, 1000)
     */
    public static int seededDraw(String algorithm, long seed) {
        return RandomGeneratorFactory.of(algorithm).create(seed).nextInt(1000);
    }

    /**
     * Tries to seed an algorithm that cannot be seeded ({@code SecureRandom} draws its entropy from
     * the operating system). Java 21 and 22 silently ignored the seed, so code that expected a
     * reproducible sequence got a random one without noticing; Java 23 throws instead.
     *
     * @param algorithm algorithm name, e.g. "SecureRandom"
     * @return "seeded" when the seed was accepted, "UnsupportedOperationException" otherwise
     */
    public static String trySeeding(String algorithm) {
        try {
            RandomGeneratorFactory.of(algorithm).create(42L);
            return "seeded";
        } catch (UnsupportedOperationException e) {
            return "UnsupportedOperationException";
        }
    }

    /**
     * Parses an integer with US grouping, either leniently (the pre-23 behaviour, still the
     * default) or strictly (new in Java 23).
     *
     * @param text the text to parse
     * @param strict whether to call {@code setStrict(true)} first
     * @return the parsed number, or "ParseException at index N" when parsing failed
     */
    public static String parseInteger(String text, boolean strict) {
        // A fresh instance each call: NumberFormat is mutable and not thread-safe, so never share
        // one configured instance between callers.
        NumberFormat format = NumberFormat.getIntegerInstance(Locale.US);
        format.setStrict(strict); // new in Java 23; the default stays lenient for compatibility
        try {
            return String.valueOf(format.parse(text));
        } catch (ParseException e) {
            // getErrorOffset() points at the first character the parser refused.
            return "ParseException at index " + e.getErrorOffset();
        }
    }

    /**
     * Shows that {@code jdk.random} is no longer a module of the running JDK.
     *
     * @return true when the module is absent
     */
    public static boolean jdkRandomModuleRemoved() {
        return ModuleLayer.boot().findModule("jdk.random").isEmpty();
    }

    /**
     * Prints the walkthrough.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Core API changes (Java 23) ==");
        Instant start = Instant.parse("2024-09-17T10:00:00Z");
        out.println("Instant.until(Instant) = " + elapsed(start, Instant.parse("2024-09-17T11:30:05Z")));
        out.println("reversed = " + elapsed(Instant.parse("2024-09-17T11:30:05Z"), start));
        out.println("algorithms in java.base: " + algorithmsAvailable(List.of("L64X128MixRandom", "Xoshiro256PlusPlus", "NoSuchAlgo")));
        out.println("jdk.random module removed: " + jdkRandomModuleRemoved());
        out.println("seeding SecureRandom -> " + trySeeding("SecureRandom") + " (Java 21/22 ignored the seed)");
        for (String text : List.of("1,234", "1,234abc", "12,34")) {
            out.println("parse \"" + text + "\": lenient=" + parseInteger(text, false)
                    + " strict=" + parseInteger(text, true));
        }
        out.println("seeded L64X128MixRandom(42) twice: " + seededDraw("L64X128MixRandom", 42) + " == " + seededDraw("L64X128MixRandom", 42));
    }

    /**
     * Runs the demo on the console.
     *
     * @param args unused
     */
    public static void main(String[] args) {
        demo(System.out);
    }
}
