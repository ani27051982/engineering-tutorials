package com.tutorials.java9.deprecation;

import java.io.PrintStream;
import java.lang.reflect.Method;

/**
 * Enhanced deprecation (JEP 277, Standard in Java 9): {@code @Deprecated} gained two elements,
 * {@code since} and {@code forRemoval}.
 *
 * <ul>
 *   <li>{@code since = "9"}: the version in which the API was deprecated.</li>
 *   <li>{@code forRemoval = true}: a <em>terminal</em> deprecation: the API will be deleted. javac then
 *       emits a stronger "removal" warning that is on by default and cannot be silenced with a plain
 *       {@code @SuppressWarnings("deprecation")}; you need {@code @SuppressWarnings("removal")}.</li>
 * </ul>
 * The JDK tool {@code jdeprscan} scans jars for uses of deprecated JDK APIs. JDK 9 itself used the
 * new elements, e.g. {@code Object.finalize()} became {@code @Deprecated(since = "9")}.
 *
 * @author Animesh Kumar Dubey
 */
public final class EnhancedDeprecationExample {

    private EnhancedDeprecationExample() {
    }

    /** An API that is discouraged but will stay. */
    public static final class LegacyApi {
        private LegacyApi() {
        }

        /**
         * Old way to compute a total.
         *
         * @param a first
         * @param b second
         * @return the sum
         * @deprecated since 2.0, use {@link Math#addExact(int, int)}, which detects overflow
         */
        @Deprecated(since = "2.0")
        public static int add(int a, int b) {
            return a + b;
        }

        /**
         * Will be deleted in the next major version.
         *
         * @return a constant
         * @deprecated since 3.0, for removal: no replacement needed
         */
        @Deprecated(since = "3.0", forRemoval = true)
        public static String legacyGreeting() {
            return "hello from the past";
        }
    }

    /**
     * Reads the deprecation metadata of a method at runtime (@Deprecated has RUNTIME retention).
     *
     * @param owner the declaring class
     * @param name method name
     * @param params parameter types
     * @return "since=..., forRemoval=..." or "not deprecated"
     * @throws NoSuchMethodException if there is no such method
     */
    public static String deprecationOf(Class<?> owner, String name, Class<?>... params) throws NoSuchMethodException {
        Method m = owner.getDeclaredMethod(name, params);
        Deprecated d = m.getAnnotation(Deprecated.class);
        if (d == null) {
            return "not deprecated";
        }
        return "since=" + (d.since().isEmpty() ? "(unspecified)" : d.since()) + ", forRemoval=" + d.forRemoval();
    }

    /**
     * Calls both deprecated methods; the suppressions show which warning category each needs.
     *
     * @return the results of the calls
     */
    @SuppressWarnings({"deprecation", "removal"}) // "removal" is required for forRemoval = true
    public static String callDeprecated() {
        return LegacyApi.add(2, 3) + " / " + LegacyApi.legacyGreeting();
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("== Enhanced deprecation (JEP 277, Standard in Java 9) ==");
        try {
            out.println("LegacyApi.add: " + deprecationOf(LegacyApi.class, "add", int.class, int.class));
            out.println("LegacyApi.legacyGreeting: " + deprecationOf(LegacyApi.class, "legacyGreeting"));
            out.println("Object.finalize (JDK): " + deprecationOf(Object.class, "finalize"));
            out.println("String.length (JDK): " + deprecationOf(String.class, "length"));
        } catch (NoSuchMethodException e) {
            out.println("unexpected: " + e);
        }
        out.println("calling them anyway: " + callDeprecated());
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
