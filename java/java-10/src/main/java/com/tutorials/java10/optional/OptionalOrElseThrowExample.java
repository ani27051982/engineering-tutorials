package com.tutorials.java10.optional;

import java.io.PrintStream;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.OptionalInt;

/**
 * {@code Optional.orElseThrow()} without arguments (Standard in Java 10), also on
 * {@code OptionalInt}, {@code OptionalLong} and {@code OptionalDouble}.
 *
 * <p>It does exactly what {@code get()} does (return the value or throw
 * {@link NoSuchElementException}), but its name says so. {@code get()} reads like a harmless
 * getter, so it was often called without checking {@code isPresent()} first. The JDK now
 * recommends {@code orElseThrow()} as the preferred alternative to {@code get()}.
 *
 * <p>Use it when an empty Optional means a bug or a broken invariant ("this id must exist");
 * use {@code orElseThrow(Supplier)} (Java 8) when you want a specific exception with a message,
 * and {@code orElse}/{@code orElseGet} when emptiness is a normal case.
 *
 * @author Animesh Kumar Dubey
 */
public final class OptionalOrElseThrowExample {

    private static final Map<Integer, String> USERS = Map.of(1, "ada", 2, "linus");

    private OptionalOrElseThrowExample() {
    }

    /**
     * Finds a user name; empty if unknown.
     *
     * @param id user id
     * @return the name, or empty
     */
    public static Optional<String> find(int id) {
        return Optional.ofNullable(USERS.get(id));
    }

    /**
     * The value must be there: orElseThrow() documents that expectation in code.
     *
     * @param id user id that must exist
     * @return the name
     * @throws NoSuchElementException if there is no such user
     */
    public static String mustFind(int id) {
        return find(id).orElseThrow();
    }

    /**
     * The same for a primitive optional: the largest of some numbers.
     *
     * @param values numbers (must not be empty)
     * @return the maximum
     * @throws NoSuchElementException for no values
     */
    public static int max(List<Integer> values) {
        OptionalInt max = values.stream().mapToInt(Integer::intValue).max();
        return max.orElseThrow();
    }

    /**
     * Describes what orElseThrow() does for a given id, for the demo.
     *
     * @param id user id
     * @return the value or the exception's name and message
     */
    public static String describe(int id) {
        try {
            return "id " + id + " -> " + mustFind(id);
        } catch (NoSuchElementException e) {
            return "id " + id + " -> NoSuchElementException: " + e.getMessage();
        }
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("== Optional.orElseThrow() (Standard in Java 10) ==");
        out.println(describe(1));
        out.println(describe(9));
        out.println("OptionalInt max of [3, 9, 4]: " + max(List.of(3, 9, 4)));
        try {
            max(List.of());
        } catch (NoSuchElementException e) {
            out.println("OptionalInt max of []: NoSuchElementException");
        }
        out.println("orElseThrow() and get() are equivalent; prefer orElseThrow() because its name warns the reader");
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
