package com.tutorials.java21.shuffle;

import java.io.PrintStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.SplittableRandom;
import java.util.random.RandomGenerator;

/**
 * {@code Collections.shuffle(List, RandomGenerator)} (new in Java 21): shuffle with any
 * {@link RandomGenerator}, not only {@link java.util.Random}.
 *
 * <p>Java 17 (JEP 356) introduced the {@code RandomGenerator} interface and fast, splittable
 * algorithms such as {@code L64X128MixRandom} and {@link SplittableRandom}, but
 * {@code Collections.shuffle} still demanded a {@code java.util.Random}. Java 21 adds the overload,
 * so a seeded modern generator gives reproducible shuffles (tests, simulations, games with replay).
 *
 * @author Animesh Kumar Dubey
 */
public final class ShuffleExample {

    private ShuffleExample() {
    }

    /**
     * Shuffles a copy of {@code items} with a seeded {@link SplittableRandom}.
     *
     * @param items the items (not modified)
     * @param seed the seed; the same seed always gives the same order
     * @param <T> element type
     * @return a shuffled copy
     */
    public static <T> List<T> shuffledCopy(List<T> items, long seed) {
        List<T> copy = new ArrayList<>(items);
        // SplittableRandom implements RandomGenerator but does not extend Random:
        // before Java 21 it could not be passed to Collections.shuffle.
        RandomGenerator generator = new SplittableRandom(seed);
        Collections.shuffle(copy, generator);
        return copy;
    }

    /**
     * Prints the walkthrough (seeded, so deterministic).
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Collections.shuffle(List, RandomGenerator) (Java 21) ==");
        List<Integer> cards = List.of(1, 2, 3, 4, 5, 6, 7, 8);
        out.println("seed 42 -> " + shuffledCopy(cards, 42));
        out.println("seed 42 again -> " + shuffledCopy(cards, 42) + " (same order)");
        out.println("original untouched -> " + cards);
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
