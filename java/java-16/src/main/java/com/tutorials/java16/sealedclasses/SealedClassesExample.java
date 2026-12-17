package com.tutorials.java16.sealedclasses;

import java.io.PrintStream;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Sealed classes (JEP 397, PREVIEW in Java 16, second preview).
 *
 * <p>A sealed class or interface restricts which classes may extend or implement it
 * ({@code permits}). Each permitted subclass must be {@code final}, {@code sealed} or
 * {@code non-sealed}. In 16 this combines naturally with the now-standard records (records are
 * implicitly final, so they are ideal permitted subclasses) and pattern matching for
 * {@code instanceof}.
 *
 * <p>What the second preview changed (compared with Java 15, JEP 360):
 * <ul>
 *   <li>reflection: {@link Class#getPermittedSubclasses()} now returns {@code Class<?>[]}
 *       (Java 15 had {@code permittedSubclasses()} returning {@code ClassDesc[]});</li>
 *   <li>{@code sealed}, {@code non-sealed} and {@code permits} are specified as contextual keywords;</li>
 *   <li>narrowing reference conversions take sealing into account: casting a sealed type to an
 *       unrelated final class is a compile-time error.</li>
 * </ul>
 * Final in Java 17 (JEP 409).
 *
 * <p><b>PREVIEW in Java 16:</b> compile and run with {@code --enable-preview} on JDK 16 exactly.
 *
 * @author Animesh Kumar Dubey
 */
public final class SealedClassesExample {

    private SealedClassesExample() {
    }

    /** The result of parsing: exactly one of the three records below. */
    public sealed interface ParseResult permits Ok, Warning, Failure {
    }

    /**
     * Parsing succeeded.
     *
     * @param value the parsed number
     */
    public record Ok(int value) implements ParseResult {
    }

    /**
     * Parsing succeeded after a fix-up.
     *
     * @param value   the parsed number
     * @param message what was fixed
     */
    public record Warning(int value, String message) implements ParseResult {
    }

    /**
     * Parsing failed.
     *
     * @param error what went wrong
     */
    public record Failure(String error) implements ParseResult {
    }

    /**
     * A sealed abstract class with a sealed and a non-sealed branch.
     */
    public abstract static sealed class Vehicle permits Car, Truck {
        /**
         * Number of wheels.
         *
         * @return the count
         */
        public abstract int wheels();
    }

    /** Final leaf. */
    public static final class Car extends Vehicle {
        @Override
        public int wheels() {
            return 4;
        }
    }

    /** Non-sealed: anyone may extend a truck. */
    public static non-sealed class Truck extends Vehicle {
        @Override
        public int wheels() {
            return 6;
        }
    }

    /** An unlisted subclass, allowed because {@link Truck} is non-sealed. */
    public static final class TowTruck extends Truck {
        @Override
        public int wheels() {
            return 10;
        }
    }

    /**
     * Parses a string into one of the sealed results.
     *
     * @param text input
     * @return Ok, Warning (input had surrounding spaces) or Failure
     */
    public static ParseResult parse(String text) {
        if (text == null) {
            return new Failure("no input");
        }
        try {
            if (!text.equals(text.strip())) {
                return new Warning(Integer.parseInt(text.strip()), "stripped spaces");
            }
            return new Ok(Integer.parseInt(text));
        } catch (NumberFormatException e) {
            return new Failure("not a number: " + text);
        }
    }

    /**
     * Turns a result into text. Because {@link ParseResult} is sealed, the three branches are
     * known to be complete (the exhaustive {@code switch} for this arrives in Java 21).
     *
     * @param result a parse result
     * @return a description
     */
    public static String render(ParseResult result) {
        if (result instanceof Ok ok) {
            return "ok " + ok.value();
        } else if (result instanceof Warning w) {
            return "ok " + w.value() + " (warning: " + w.message() + ")";
        } else if (result instanceof Failure f) {
            return "error: " + f.error();
        }
        throw new IllegalStateException("not a permitted subclass: " + result);
    }

    /**
     * Lists the permitted subclasses of a sealed type with the Java 16 reflection API.
     *
     * @param type a class
     * @return simple names of the permitted subclasses, or an empty list if not sealed
     */
    public static List<String> permitted(Class<?> type) {
        if (!type.isSealed()) {
            return List.of();
        }
        return Arrays.stream(type.getPermittedSubclasses())
                .map(Class::getSimpleName)
                .collect(Collectors.toList());
    }

    /**
     * Prints a deterministic walkthrough.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Sealed classes [PREVIEW in Java 16, JEP 397, second preview] ==");
        for (String input : new String[]{"42", " 7 ", "x1", null}) {
            ParseResult result = parse(input);
            out.println("parse(" + (input == null ? "null" : "\"" + input + "\"") + ") = " + result
                    + " -> " + render(result));
        }
        out.println("ParseResult permits " + permitted(ParseResult.class));
        out.println("Vehicle permits     " + permitted(Vehicle.class));
        out.println("Truck is sealed?    " + Truck.class.isSealed() + " (non-sealed)");
        for (Vehicle v : List.of(new Car(), new Truck(), new TowTruck())) {
            out.println(v.getClass().getSimpleName() + " has " + v.wheels() + " wheels");
        }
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
