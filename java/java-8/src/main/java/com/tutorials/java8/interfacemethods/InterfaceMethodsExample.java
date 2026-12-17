package com.tutorials.java8.interfacemethods;

import java.io.PrintStream;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * Default and static interface methods (JEP 126 "virtual extension methods", Standard in Java 8).
 *
 * <p><strong>Problem solved:</strong> before Java 8, adding a method to a published interface
 * broke every class that implemented it. The JDK itself needed {@code Collection.stream()},
 * {@code Iterable.forEach()} and {@code Map.getOrDefault()} without breaking millions of
 * existing collection classes. A {@code default} method has a body in the interface; existing
 * implementations inherit it, and can still override it.
 *
 * <p>A {@code static} interface method is a utility that belongs to the interface (like
 * {@code Comparator.naturalOrder()}), so there is no need for a separate {@code Comparators}
 * helper class. Static interface methods are <em>not</em> inherited by implementing classes:
 * you always call them as {@code Interface.method()}.
 *
 * <p><strong>Conflict rules</strong> when a class inherits the same default from two places:
 * <ol>
 *   <li>Classes win: a method from a superclass beats any interface default.</li>
 *   <li>More specific interfaces win: a sub-interface's default beats its parent's.</li>
 *   <li>Otherwise the class must override and may pick one with {@code X.super.method()}.</li>
 * </ol>
 *
 * @author Animesh Kumar Dubey
 */
public final class InterfaceMethodsExample {

    private InterfaceMethodsExample() {
    }

    /** An interface that grew a default method after it was first published. */
    public interface Shape {
        /**
         * The one abstract method every shape must implement.
         *
         * @return the area
         */
        double area();

        /**
         * Added "later" as a default, so old implementations keep compiling.
         *
         * @return a description that uses the abstract method
         */
        default String describe() {
            return name() + " with area " + String.format(java.util.Locale.ROOT, "%.2f", area());
        }

        /**
         * Another default; implementations may override it.
         *
         * @return the shape's name
         */
        default String name() {
            return "shape";
        }

        /**
         * Static factory living on the interface itself; call as {@code Shape.square(2)}.
         *
         * @param side the side length
         * @return a square shape
         */
        static Shape square(double side) {
            return () -> side * side; // Shape is functional (one abstract method), so a lambda works
        }
    }

    /** An old implementation written before {@code describe()} existed: it still compiles. */
    public static final class Circle implements Shape {
        private final double radius;

        /**
         * Creates a circle.
         *
         * @param radius the radius
         */
        public Circle(double radius) {
            this.radius = radius;
        }

        @Override
        public double area() {
            return Math.PI * radius * radius;
        }

        @Override
        public String name() {
            return "circle"; // overriding a default is allowed
        }
    }

    /** First interface with a default {@code hello()}. */
    public interface English {
        /**
         * Greets in English.
         *
         * @return an English greeting
         */
        default String hello() {
            return "Hello";
        }
    }

    /** Second, unrelated interface with the same default signature. */
    public interface French {
        /**
         * Greets in French.
         *
         * @return a French greeting
         */
        default String hello() {
            return "Bonjour";
        }
    }

    /**
     * Implements both: the compiler forces an override (rule 3), and {@code X.super.hello()}
     * picks one of the inherited defaults explicitly.
     */
    public static final class Bilingual implements English, French {
        @Override
        public String hello() {
            return English.super.hello() + " / " + French.super.hello();
        }
    }

    /** Sub-interface overriding the parent's default (rule 2: more specific wins). */
    public interface BritishEnglish extends English {
        @Override
        default String hello() {
            return "Hello, mate";
        }
    }

    /** Implements both English and BritishEnglish: no conflict, BritishEnglish is more specific. */
    public static final class Londoner implements English, BritishEnglish {
    }

    /** A class with a concrete {@code hello()} method. */
    public static class Base {
        /**
         * Concrete method in a superclass.
         *
         * @return the class greeting
         */
        public String hello() {
            return "Hi from the class";
        }
    }

    /** Rule 1: the superclass method beats the interface default. */
    public static final class Child extends Base implements English {
    }

    /**
     * Collects the results of every conflict rule.
     *
     * @return one line per rule
     */
    public static List<String> conflictRules() {
        List<String> lines = new ArrayList<>();
        lines.add("class wins:            " + new Child().hello());
        lines.add("more specific wins:    " + new Londoner().hello());
        lines.add("explicit X.super pick: " + new Bilingual().hello());
        return lines;
    }

    /**
     * Uses reflection to show which interface methods are defaults ({@link Method#isDefault()}
     * is itself new in Java 8). Results are sorted so the output is deterministic.
     *
     * @return "name:default" or "name:abstract/static" per declared method of {@link Shape}
     */
    public static List<String> reflectShapeMethods() {
        List<String> out = new ArrayList<>();
        for (Method m : Shape.class.getDeclaredMethods()) {
            String kind;
            if (m.isDefault()) {
                kind = "default";
            } else if (java.lang.reflect.Modifier.isStatic(m.getModifiers())) {
                kind = "static";
            } else {
                kind = "abstract";
            }
            // Lambdas inside the interface compile to private synthetic methods; skip those.
            if (!m.isSynthetic()) {
                out.add(m.getName() + ":" + kind);
            }
        }
        java.util.Collections.sort(out);
        return out;
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("== Default and static interface methods (JEP 126, Standard in Java 8) ==");
        out.println(new Circle(1).describe());
        out.println(Shape.square(3).describe());
        for (String line : conflictRules()) {
            out.println(line);
        }
        out.println("Shape methods via reflection: " + reflectShapeMethods());
        // A JDK example of a default method: Iterable.forEach was added in Java 8 this way.
        StringBuilder sb = new StringBuilder();
        java.util.Arrays.asList("a", "b", "c").forEach(sb::append);
        out.println("Iterable.forEach (a JDK default method): " + sb);
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
