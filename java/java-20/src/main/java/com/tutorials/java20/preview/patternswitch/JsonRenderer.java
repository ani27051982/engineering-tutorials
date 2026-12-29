package com.tutorials.java20.preview.patternswitch;

import java.io.PrintStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.StringJoiner;
import java.util.TreeMap;

/**
 * JEP 433 (PREVIEW in Java 20, fourth preview): pattern matching for {@code switch}.
 *
 * <p>A {@code case} label can be a type pattern ({@code case JString s}), a record pattern
 * ({@code case JNumber(var n)}), carry a {@code when} guard, and {@code case null} can be
 * handled inside the switch. A switch over a sealed hierarchy that covers every permitted
 * subtype is exhaustive and needs no {@code default}. This lesson renders and inspects a tiny
 * JSON model, a typical sealed-hierarchy use case. What the fourth preview changed:
 * <ul>
 *   <li>an exhaustive switch over an <b>enum</b> that meets a constant added after compilation
 *       now throws {@link MatchException} (it used to be {@link IncompatibleClassChangeError}),
 *       the same exception as for sealed hierarchies;</li>
 *   <li>the grammar for switch labels was simplified;</li>
 *   <li>type arguments of generic record patterns are inferred in switches too
 *       ({@code case Result.Ok(var value)} for a {@code Result<String>}, see {@link #unwrap}).</li>
 * </ul>
 * Preview: compile and run with {@code --enable-preview} on JDK 20. Final in Java 21.
 *
 * @author Animesh Kumar Dubey
 */
public final class JsonRenderer {

    /** A JSON value. Sealed: the compiler knows every kind of value there is. */
    public sealed interface Json permits JNull, JBool, JNumber, JString, JArray, JObject {
    }

    /** JSON null. */
    public record JNull() implements Json {
    }

    /** true / false. */
    public record JBool(boolean value) implements Json {
    }

    /** A number. JSON cannot write infinity or NaN (RFC 8259), so they are refused here. */
    public record JNumber(double value) implements Json {
        /** Rejects the three doubles that have no JSON form. */
        public JNumber {
            if (!Double.isFinite(value)) {
                throw new IllegalArgumentException("not a JSON number: " + value);
            }
        }
    }

    /** A string. */
    public record JString(String value) implements Json {
    }

    /** An array of values. */
    public record JArray(List<Json> items) implements Json {
    }

    /** An object; members are kept sorted by name so rendering is deterministic. */
    public record JObject(Map<String, Json> members) implements Json {
        /** Copies the members into a sorted map. */
        public JObject {
            members = new TreeMap<>(members);
        }
    }

    /** A generic result type: inference of type arguments in record patterns (Java 20). */
    public sealed interface Result<T> permits Result.Ok, Result.Err {
        /** Success with a value. */
        record Ok<T>(T value) implements Result<T> {
        }

        /** Failure with a message. */
        record Err<T>(String message) implements Result<T> {
        }
    }

    /** Traffic light, for the enum part of the lesson. */
    public enum Light { RED, AMBER, GREEN }

    private JsonRenderer() {
    }

    /**
     * Renders any JSON value. Exhaustive over the sealed interface: no default. Adding a new
     * kind of value makes this method a compile error until it is handled.
     */
    public static String render(Json json) {
        return switch (json) {
            case JNull n -> "null";
            case JBool(var b) -> Boolean.toString(b);
            // Whole numbers print without ".0"; the guard picks out those that fit a long
            // (a cast of a larger double would stop at Long.MAX_VALUE).
            case JNumber(var d) when d == Math.rint(d) && d >= -0x1p63 && d < 0x1p63 -> Long.toString((long) d);
            case JNumber(var d) -> Double.toString(d);
            case JString(var s) -> quote(s);
            case JArray(var items) -> {
                StringJoiner joiner = new StringJoiner(",", "[", "]");
                items.forEach(item -> joiner.add(render(item)));
                yield joiner.toString();
            }
            case JObject(var members) -> {
                StringJoiner joiner = new StringJoiner(",", "{", "}");
                members.forEach((name, value) -> joiner.add(quote(name) + ":" + render(value)));
                yield joiner.toString();
            }
        };
    }

    /** A JSON string literal: the quote, the backslash and control characters must be escaped (RFC 8259). */
    private static String quote(String text) {
        StringBuilder quoted = new StringBuilder("\"");
        for (char c : text.toCharArray()) {
            if (c == '"' || c == '\\') {
                quoted.append('\\').append(c);
            } else if (c < ' ') {
                quoted.append(String.format(java.util.Locale.ROOT, "\\u%04x", (int) c));
            } else {
                quoted.append(c);
            }
        }
        return quoted.append('"').toString();
    }

    /**
     * Describes anything, Json or not: guards, record patterns, {@code case null} and
     * {@code default} in one switch. Guarded cases come before the unguarded case of the same
     * type, otherwise they would be dominated (compile error).
     */
    public static String describe(Object o) {
        return switch (o) {
            case null -> "Java null (not JSON null)";
            case JString(var s) when s.isEmpty() -> "an empty JSON string";
            case JArray(var items) when items.isEmpty() -> "an empty JSON array";
            case JArray(var items) -> "a JSON array of " + items.size();
            case Json j -> "JSON " + j.getClass().getSimpleName() + " " + render(j);
            case String s -> "a Java string, not JSON yet";
            default -> "not JSON: " + o.getClass().getSimpleName();
        };
    }

    /** Collects every string value in a document, depth first, using nested patterns. */
    public static List<String> strings(Json json) {
        List<String> found = new ArrayList<>();
        collect(json, found);
        return found;
    }

    private static void collect(Json json, List<String> found) {
        switch (json) {
            case JString(var s) -> found.add(s);
            case JArray(var items) -> items.forEach(item -> collect(item, found));
            case JObject(var members) -> members.values().forEach(value -> collect(value, found));
            case JNull n -> { }
            case JBool b -> { }
            case JNumber n -> { }
        }
    }

    /**
     * Exhaustive switch over a generic sealed type. The compiler infers
     * {@code Result.Ok<String>} for {@code case Result.Ok(var value)}, so {@code value} is a
     * String.
     */
    public static String unwrap(Result<String> result) {
        return switch (result) {
            case Result.Ok(var value) -> "ok: " + value;
            case Result.Err(var message) -> "error: " + message;
        };
    }

    /**
     * Exhaustive switch expression over an enum, no default. If a constant were added to
     * {@link Light} without recompiling this class, Java 20 would throw MatchException here.
     */
    public static Light next(Light light) {
        return switch (light) {
            case RED -> Light.GREEN;
            case GREEN -> Light.AMBER;
            case AMBER -> Light.RED;
        };
    }

    /** Without case null a pattern switch throws NullPointerException for null. */
    public static String renderNullable(Json json) {
        return render(json);
    }

    /** Prints the walkthrough. */
    public static void demo(PrintStream out) {
        out.println("[PREVIEW in Java 20, JEP 433 (4th preview)] pattern matching for switch");
        Json doc = new JObject(Map.of(
                "name", new JString("Duke"),
                "age", new JNumber(28),
                "score", new JNumber(9.5),
                "tags", new JArray(List.of(new JString("java"), new JString("20"))),
                "active", new JBool(true),
                "manager", new JNull()));
        out.println("render(doc) = " + render(doc));
        out.println("strings(doc) = " + strings(doc));
        for (Object o : new Object[] {null, new JString(""), new JArray(List.of()),
                new JArray(List.of(new JNumber(1), new JNumber(2))), new JBool(false), "{}", 42}) {
            out.println("describe(" + o + ") = " + describe(o));
        }
        out.println("unwrap(Ok(\"saved\")) = " + unwrap(new Result.Ok<>("saved")));
        out.println("unwrap(Err(\"disk full\")) = " + unwrap(new Result.Err<>("disk full")));
        out.println("next(RED) = " + next(Light.RED) + ", next(GREEN) = " + next(Light.GREEN)
                + ", next(AMBER) = " + next(Light.AMBER));
        try {
            renderNullable(null);
        } catch (NullPointerException e) {
            out.println("render(null) without case null -> NullPointerException");
        }
    }

    /** Runs the demo on the console (needs --enable-preview on JDK 20). */
    public static void main(String[] args) {
        demo(System.out);
    }
}
