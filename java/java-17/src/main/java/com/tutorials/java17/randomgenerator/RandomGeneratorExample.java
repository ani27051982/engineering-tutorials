package com.tutorials.java17.randomgenerator;

import java.io.PrintStream;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.SplittableRandom;
import java.util.random.RandomGenerator;
import java.util.random.RandomGeneratorFactory;
import java.util.stream.Collectors;

/**
 * Enhanced pseudo-random number generators (JEP 356, STANDARD in Java 17).
 *
 * <p>Before 17, {@code Random}, {@code SplittableRandom}, {@code ThreadLocalRandom} and
 * {@code SecureRandom} shared no common interface and duplicated a lot of code; adding a better
 * algorithm meant adding yet another class. Java 17 introduces package {@code java.util.random}:
 * <ul>
 *   <li>{@link RandomGenerator}: one interface for all generators ({@code nextInt(bound)},
 *       {@code nextInt(origin, bound)}, {@code nextDouble(origin, bound)}, {@code nextGaussian(mean,
 *       stddev)}, {@code nextExponential()}, streams). The legacy classes implement it now.</li>
 *   <li>Sub-interfaces by capability: {@code SplittableGenerator} (fork a statistically independent
 *       child, good for parallel streams), {@code JumpableGenerator} / {@code LeapableGenerator} (skip
 *       far ahead in the sequence to get non-overlapping sub-sequences).</li>
 *   <li>{@link RandomGeneratorFactory}: find algorithms by NAME and properties
 *       ({@code stateBits}, {@code period}, {@code isSplittable}, ...) and create instances, seeded or not.</li>
 *   <li>New algorithms: the LXM family ({@code L64X128MixRandom}, ...), {@code Xoshiro256PlusPlus},
 *       {@code Xoroshiro128PlusPlus}.</li>
 * </ul>
 * Program against {@code RandomGenerator}, pick the algorithm by name in one place, and seed it in
 * tests to get reproducible sequences. None of these are for cryptography: use {@code SecureRandom}.
 *
 * @author Animesh Kumar Dubey
 */
public final class RandomGeneratorExample {

    private RandomGeneratorExample() {
    }

    /**
     * Creates a seeded generator of the named algorithm; same seed, same sequence, every run.
     *
     * @param algorithm e.g. "L64X128MixRandom"
     * @param seed      the seed
     * @return a new generator
     * @throws IllegalArgumentException for an unknown algorithm name
     */
    public static RandomGenerator seeded(String algorithm, long seed) {
        return RandomGeneratorFactory.of(algorithm).create(seed);
    }

    /**
     * Rolls dice with any generator: code that depends only on the interface.
     *
     * @param random any RandomGenerator (legacy or new)
     * @param count  how many rolls
     * @return the rolls, each in 1..6
     */
    public static int[] rollDice(RandomGenerator random, int count) {
        // ints(count, origin, bound) existed on Random since Java 8; now every generator has it, and
        // the single-value nextInt(origin, bound) too: no more "1 + nextInt(6)" arithmetic.
        return random.ints(count, 1, 7).toArray();
    }

    /**
     * Shuffles a copy of a list with a seeded generator (Fisher-Yates).
     *
     * @param items  items
     * @param random generator
     * @param <T>    element type
     * @return a shuffled copy
     */
    public static <T> List<T> shuffled(List<T> items, RandomGenerator random) {
        @SuppressWarnings("unchecked")
        T[] array = (T[]) items.toArray();
        for (int i = array.length - 1; i > 0; i--) {
            int j = random.nextInt(i + 1);
            T tmp = array[i];
            array[i] = array[j];
            array[j] = tmp;
        }
        return Arrays.asList(array);
    }

    /**
     * Names of all algorithms available in this JDK, sorted, with their group.
     *
     * @return e.g. "L64X128MixRandom (LXM)"
     */
    public static List<String> algorithms() {
        return RandomGeneratorFactory.all()
                .filter(f -> !f.isDeprecated())
                .map(f -> f.name() + " (" + f.group() + ")")
                .sorted()
                .collect(Collectors.toList());
    }

    /**
     * Splits a splittable generator into independent children, e.g. one per worker thread.
     *
     * @param seed  seed of the parent
     * @param count number of children
     * @return the first value of each child
     */
    public static List<Integer> splitChildren(long seed, int count) {
        RandomGenerator.SplittableGenerator parent =
                (RandomGenerator.SplittableGenerator) seeded("L64X128MixRandom", seed);
        return parent.splits(count).map(child -> child.nextInt(1000)).collect(Collectors.toList());
    }

    /**
     * Uses a jumpable generator: each {@code jump()} advances 2^128 steps for Xoshiro256PlusPlus,
     * giving non-overlapping streams for parallel simulations.
     *
     * @param seed seed
     * @return first value from the original and from a jumped copy
     */
    public static String jumpDemo(long seed) {
        RandomGenerator.JumpableGenerator gen =
                (RandomGenerator.JumpableGenerator) seeded("Xoshiro256PlusPlus", seed);
        RandomGenerator.JumpableGenerator copy = gen.copy();
        copy.jump();
        return "original " + gen.nextInt(1000) + ", jumped copy " + copy.nextInt(1000)
                + ", jumpDistance 2^" + Math.round(Math.log(gen.jumpDistance()) / Math.log(2));
    }

    /**
     * Prints a deterministic walkthrough: every generator is seeded.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Enhanced pseudo-random generators (JEP 356, Java 17) ==");
        out.println("algorithms: " + algorithms());
        out.println("default algorithm: " + RandomGeneratorFactory.getDefault().name());
        RandomGeneratorFactory<RandomGenerator> lxm = RandomGeneratorFactory.of("L64X128MixRandom");
        out.println("L64X128MixRandom: stateBits=" + lxm.stateBits() + ", splittable=" + lxm.isSplittable()
                + ", jumpable=" + lxm.isJumpable());
        out.println("L64X128MixRandom(seed 42) dice: " + Arrays.toString(rollDice(seeded("L64X128MixRandom", 42), 10)));
        out.println("same seed again           dice: " + Arrays.toString(rollDice(seeded("L64X128MixRandom", 42), 10)));
        out.println("legacy new Random(42)     dice: " + Arrays.toString(rollDice(new Random(42), 10))
                + "  (Random implements RandomGenerator now)");
        out.println("SplittableRandom(42)      dice: " + Arrays.toString(rollDice(new SplittableRandom(42), 10)));
        out.println("shuffled(A..F, seed 7) = " + shuffled(List.of("A", "B", "C", "D", "E", "F"), seeded("L64X128MixRandom", 7)));
        out.println("split into 3 children (seed 1): " + splitChildren(1, 3));
        out.println("Xoshiro256PlusPlus(seed 5): " + jumpDemo(5));
        RandomGenerator g = seeded("L64X128MixRandom", 99);
        out.println("nextInt(10, 20) = " + g.nextInt(10, 20) + ", nextLong(1000) = " + g.nextLong(1000)
                + ", nextBoolean = " + g.nextBoolean());
    }

    /**
     * Runs the demo on the console.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        demo(System.out);
    }
}
