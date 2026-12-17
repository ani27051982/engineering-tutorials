package com.tutorials.java11.nestmates;

import java.io.PrintStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Nest-based access control (JEP 181, Java 11).
 *
 * <p>The Java language has always let a nested class use the private members of its enclosing
 * class (and vice versa). The JVM, however, treated each class file separately, so before Java 11
 * javac had to generate hidden package-private "bridge" methods ({@code access$000}) for every
 * such private access. Side effects: extra methods, a slightly larger attack surface, and a
 * surprise for reflection: {@code Method.invoke} on a private method of the outer class failed
 * with {@code IllegalAccessException} even though the same call compiled fine in source.
 *
 * <p>Java 11 adds "nests" to the class-file format: the top-level class is the <i>nest host</i>
 * and its nested classes are <i>nest members</i>. Nestmates may access each other's private
 * members directly, so the bridges are gone and reflection agrees with the language. New
 * reflection methods: {@link Class#getNestHost()}, {@link Class#getNestMembers()} and
 * {@link Class#isNestmateOf(Class)}.
 *
 * <p>Status: Standard (JEP 181, JVM + reflection API).
 *
 * @author Animesh Kumar Dubey
 */
public final class NestmatesExample {

    /** Private state of the nest host; the nested classes below read it directly. */
    private int counter = 41;

    private NestmatesExample() {
    }

    /** Private method of the host, called reflectively from a nest member in {@link Inner#callHostPrivately}. */
    private String secret() {
        return "secret #" + (++counter);
    }

    /**
     * A nest member (inner class). It can use the host's private members; since Java 11 that is
     * a real JVM-level private access, not a call through a synthetic accessor.
     *
     * @author Animesh Kumar Dubey
     */
    public static final class Inner {

        /**
         * Calls the host's private {@code secret()} through reflection WITHOUT setAccessible(true).
         *
         * <p>This works since Java 11 because Inner and NestmatesExample are nestmates; in Java 10
         * it threw IllegalAccessException.
         */
        public static String callHostPrivately() throws ReflectiveOperationException {
            Method secret = NestmatesExample.class.getDeclaredMethod("secret");
            return (String) secret.invoke(new NestmatesExample());
        }

        /** Reads the host's private field reflectively, again with no setAccessible. */
        public static int readHostCounter() throws ReflectiveOperationException {
            Field field = NestmatesExample.class.getDeclaredField("counter");
            return field.getInt(new NestmatesExample());
        }
    }

    /**
     * A second nest member, an interface, to show that every kind of nested type joins the nest.
     *
     * @author Animesh Kumar Dubey
     */
    public interface Listener {
        /** Called on an event. */
        void onEvent(String name);
    }

    /** The nest host of {@code type}; for a top-level class that is the class itself. */
    public static Class<?> host(Class<?> type) {
        return type.getNestHost();
    }

    /**
     * Simple names of all nest members, host included, sorted for a stable result.
     *
     * <p>The JDK guarantees the host comes first in {@code getNestMembers()} but not the order of
     * the rest, so the tutorial sorts them.
     */
    public static List<String> members(Class<?> type) {
        return Arrays.stream(type.getNestMembers())
                .map(Class::getSimpleName)
                .sorted()
                .collect(Collectors.toList());
    }

    /** {@code isNestmateOf}: true when both classes have the same nest host. */
    public static boolean nestmates(Class<?> a, Class<?> b) {
        return a.isNestmateOf(b);
    }

    /** Names of the synthetic {@code access$NNN} bridge methods in the host (none since Java 11). */
    public static List<String> syntheticAccessors(Class<?> type) {
        return Arrays.stream(type.getDeclaredMethods())
                .filter(Method::isSynthetic)
                .map(Method::getName)
                .filter(name -> name.startsWith("access$"))
                .sorted()
                .collect(Collectors.toList());
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("[STANDARD in Java 11, JEP 181] nest-based access control");
        out.println("Inner.getNestHost() = " + host(Inner.class).getSimpleName());
        out.println("NestmatesExample.getNestHost() = " + host(NestmatesExample.class).getSimpleName());
        out.println("getNestMembers() (sorted) = " + members(NestmatesExample.class));
        out.println("Inner.isNestmateOf(Listener) = " + nestmates(Inner.class, Listener.class));
        out.println("Inner.isNestmateOf(String) = " + nestmates(Inner.class, String.class));
        try {
            out.println("reflective call of private secret() from Inner = " + Inner.callHostPrivately());
            out.println("reflective read of private counter from Inner = " + Inner.readHostCounter());
        } catch (ReflectiveOperationException e) {
            out.println("reflection failed: " + e);
        }
        out.println("synthetic access$ bridges in the host = " + syntheticAccessors(NestmatesExample.class));
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
