package com.tutorials.java16.valuebased;

import java.io.PrintStream;
import java.lang.reflect.Constructor;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/**
 * Warnings for value-based classes (JEP 390, Java 16).
 *
 * <p>Some JDK classes are <em>value-based</em>: instances that are {@code equals} are meant to be
 * interchangeable, and code must not depend on their identity ({@code ==}, identity hash code,
 * synchronization). Examples: the primitive wrappers ({@code Integer}, {@code Double}, ...),
 * {@code Optional}, {@code java.time} classes, {@code List.of(...)} results. Project Valhalla plans
 * to turn some of them into identity-free value classes, so Java 16:
 * <ul>
 *   <li>marks them internally with {@code @jdk.internal.ValueBased};</li>
 *   <li>deprecates the wrapper constructors such as {@code new Integer(5)} <b>for removal</b>
 *       (use {@code Integer.valueOf(5)} or autoboxing);</li>
 *   <li>makes javac warn ({@code -Xlint:synchronization}, on by default) about
 *       {@code synchronized} on an instance of a value-based class;</li>
 *   <li>adds the JVM diagnostic {@code -XX:+UnlockDiagnosticVMOptions
 *       -XX:DiagnoseSyncOnValueBasedClasses=1} (fatal error) or {@code =2} (log) to find such
 *       synchronization at run time.</li>
 * </ul>
 * The integration tests compile a snippet to capture the javac warning and run the JVM diagnostic.
 *
 * @author Animesh Kumar Dubey
 */
public final class ValueBasedExample {

    private ValueBasedExample() {
    }

    /**
     * Reads the {@link Deprecated} annotation of a wrapper constructor.
     *
     * @param wrapper a wrapper class such as Integer.class
     * @param primitive the matching primitive type such as int.class
     * @return "forRemoval=..., since=..."
     */
    public static String constructorDeprecation(Class<?> wrapper, Class<?> primitive) {
        try {
            Constructor<?> constructor = wrapper.getConstructor(primitive);
            Deprecated deprecated = constructor.getAnnotation(Deprecated.class);
            return deprecated == null ? "not deprecated"
                    : "forRemoval=" + deprecated.forRemoval() + ", since=" + deprecated.since();
        } catch (NoSuchMethodException e) {
            return "constructor removed";
        }
    }

    /**
     * The supported way to get a wrapper: valueOf (or autoboxing), which may return cached
     * instances. Never compare the results with {@code ==}.
     *
     * @param a first value
     * @param b second value
     * @return true when the boxed values are equal by {@code equals}
     */
    public static boolean boxedEquals(int a, int b) {
        Integer x = Integer.valueOf(a);
        Integer y = Integer.valueOf(b);
        return x.equals(y);
    }

    /**
     * A safe replacement for synchronizing on a value-based object: a dedicated lock object.
     */
    public static final class Counter {
        /** Identity object used only for locking (never lock on the Integer itself). */
        private final Object lock = new Object();
        private Integer count = 0;

        /**
         * Adds one, thread-safely.
         *
         * @return the new count
         */
        public int increment() {
            synchronized (lock) {
                count = count + 1; // boxing creates/reuses Integer objects: they are values, not locks
                return count;
            }
        }
    }

    /**
     * Some value-based classes from the JDK, to recognise them in code reviews.
     *
     * @return simple names of example value-based classes
     */
    public static List<String> examples() {
        return List.of(Integer.class.getSimpleName(), Optional.class.getSimpleName(),
                LocalDate.class.getSimpleName(), "List.of(...) results");
    }

    /**
     * Prints a deterministic walkthrough.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Warnings for value-based classes (JEP 390, Java 16) ==");
        out.println("new Integer(int)   : " + constructorDeprecation(Integer.class, int.class));
        out.println("new Double(double) : " + constructorDeprecation(Double.class, double.class));
        out.println("new Boolean(bool)  : " + constructorDeprecation(Boolean.class, boolean.class));
        out.println("Integer.valueOf(1000).equals(Integer.valueOf(1000)) = " + boxedEquals(1000, 1000));
        Counter counter = new Counter();
        counter.increment();
        out.println("Counter with a private lock object -> " + counter.increment());
        out.println("value-based examples: " + examples());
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
