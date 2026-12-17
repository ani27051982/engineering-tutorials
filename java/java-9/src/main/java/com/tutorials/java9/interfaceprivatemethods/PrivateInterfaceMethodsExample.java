package com.tutorials.java9.interfaceprivatemethods;

import java.io.PrintStream;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Private interface methods (part of JEP 213 "Milling Project Coin", Standard in Java 9).
 *
 * <p>Java 8 gave interfaces {@code default} and {@code static} methods but no way to share code
 * between them without making the helper {@code public} (every interface member was public).
 * Java 9 allows {@code private} and {@code private static} methods in interfaces: real helper
 * methods that implementations cannot see or call.
 *
 * <p>Rules: a private interface method must have a body, cannot be {@code default} or
 * {@code abstract}, and a {@code private static} one can be called from static and default
 * methods, while a {@code private} instance one only from default (and other private instance)
 * methods.
 *
 * @author Animesh Kumar Dubey
 */
public final class PrivateInterfaceMethodsExample {

    private PrivateInterfaceMethodsExample() {
    }

    /** A logger interface whose default methods share private helpers. */
    public interface AuditLog {
        /**
         * The single abstract method implementations provide.
         *
         * @param line a formatted line
         */
        void write(String line);

        /**
         * Logs an info line.
         *
         * @param message the message
         */
        default void info(String message) {
            write(format("INFO", message)); // calls the private helper
        }

        /**
         * Logs a warning line.
         *
         * @param message the message
         */
        default void warn(String message) {
            write(format("WARN", message));
        }

        /**
         * Private instance helper: shared by the defaults, invisible to implementations and callers.
         * Before Java 9 this had to be a public default method that polluted the API.
         */
        private String format(String level, String message) {
            return "[" + level + "] " + sanitize(message);
        }

        /** Private static helper: usable from static and instance members of the interface. */
        private static String sanitize(String message) {
            return message == null ? "(null)" : message.replace('\n', ' ').trim();
        }

        /**
         * Static factory that also uses the private static helper.
         *
         * @param sink where lines go
         * @return an AuditLog writing into the list
         */
        static AuditLog into(List<String> sink) {
            return line -> sink.add(line);
        }

        /**
         * Static utility using the private static helper.
         *
         * @param raw text from outside
         * @return the sanitized text
         */
        static String clean(String raw) {
            return sanitize(raw);
        }
    }

    /**
     * Logs a few lines through the defaults.
     *
     * @return the formatted lines
     */
    public static List<String> logSomething() {
        List<String> lines = new ArrayList<>();
        AuditLog log = AuditLog.into(lines);
        log.info("user logged in");
        log.warn("  disk almost\nfull  ");
        log.info(null);
        return lines;
    }

    /**
     * Reflection shows the helpers are really private members of the interface.
     *
     * @return "name:modifiers" for the declared, non-synthetic methods, sorted
     */
    public static List<String> declaredMethods() {
        List<String> out = new ArrayList<>();
        for (Method m : AuditLog.class.getDeclaredMethods()) {
            if (m.isSynthetic()) {
                continue; // skip compiler-generated lambda bodies
            }
            String kind = m.isDefault() ? "default" : Modifier.isAbstract(m.getModifiers()) ? "abstract" : "";
            String vis = Modifier.isPrivate(m.getModifiers()) ? "private" : "public";
            String stat = Modifier.isStatic(m.getModifiers()) ? " static" : "";
            out.add(m.getName() + ":" + vis + stat + (kind.isEmpty() ? "" : " " + kind));
        }
        Collections.sort(out);
        return out;
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("== Private interface methods (JEP 213, Standard in Java 9) ==");
        for (String line : logSomething()) {
            out.println(line);
        }
        out.println("static clean(\" a\\nb \") = '" + AuditLog.clean(" a\nb ") + "'");
        out.println("declared methods: " + declaredMethods());
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
