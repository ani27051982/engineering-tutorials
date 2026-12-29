package com.tutorials.java18.preview.patternswitch;

import java.io.PrintStream;
import java.util.List;

/**
 * JEP 420 (PREVIEW in Java 18, second preview): pattern matching for {@code switch}.
 *
 * <p>A classic {@code switch} could only compare a value with constants. With pattern matching
 * a {@code case} can test the <em>type</em> of the selector and bind a variable at the same
 * time, which replaces long {@code if (o instanceof A a) ... else if (o instanceof B b) ...}
 * chains. The Java 18 form of the feature (it became final in Java 21 with changes) has:
 * <ul>
 *   <li><b>type patterns</b> in case labels: {@code case Circle c -> ...};</li>
 *   <li><b>guarded patterns</b> written {@code case Circle c && c.radius() > 10 -> ...}
 *       (Java 19 replaced {@code &&} with the {@code when} keyword);</li>
 *   <li><b>parenthesized patterns</b> {@code (p)}, e.g. {@code o instanceof (String s && s.isEmpty())}
 *       (removed again in Java 21);</li>
 *   <li><b>{@code case null}</b>: a pattern switch can handle {@code null} itself instead of
 *       throwing {@link NullPointerException} (without it, null still throws, unless a type
 *       pattern covers the whole selector type: {@code case Object o} matches null until Java 18);</li>
 *   <li><b>exhaustiveness</b>: a switch over a sealed hierarchy that covers every permitted
 *       subtype needs no {@code default}; the compiler checks it;</li>
 *   <li><b>dominance</b>: a case that can never match because an earlier one catches all its
 *       values ({@code case Shape s} before {@code case Circle c}) is a compile-time error.
 *       New in this second preview: a constant label must come before a guarded pattern of the
 *       same type.</li>
 * </ul>
 * Being a preview, it compiles and runs only with {@code --enable-preview} on JDK 18 exactly.
 *
 * @author Animesh Kumar Dubey
 */
public final class PatternSwitch {

    /** A sealed hierarchy: the compiler knows these three records are the only shapes. */
    public sealed interface Shape permits Circle, Square, Rectangle {
    }

    /** A circle with a radius. */
    public record Circle(double radius) implements Shape {
    }

    /** A square with a side length. */
    public record Square(double side) implements Shape {
    }

    /** A rectangle with width and height. */
    public record Rectangle(double width, double height) implements Shape {
    }

    private PatternSwitch() {
    }

    /**
     * Area of any shape. No {@code default}: the switch is exhaustive because {@link Shape} is
     * sealed and every permitted subtype has a case. Adding a fourth shape makes this a compile
     * error instead of a run-time surprise.
     */
    public static double area(Shape shape) {
        return switch (shape) {
            case Circle c -> Math.PI * c.radius() * c.radius();
            case Square s -> s.side() * s.side();
            case Rectangle r -> r.width() * r.height();
        };
    }

    /**
     * Describes any object: type patterns, guarded patterns ({@code &&}), {@code case null}
     * and {@code default} in one switch. Order matters: the guarded {@code String} case must
     * come before the unguarded one, otherwise the unguarded case would dominate it.
     */
    public static String describe(Object value) {
        return switch (value) {
            case null -> "null (handled by case null, no NullPointerException)";
            case String s && s.isEmpty() -> "an empty string";
            case String s -> "a string of length " + s.length();
            case Integer i && i > 100 -> "a big integer " + i;
            case Integer i -> "an integer " + i;
            case Shape shape -> "a shape with area " + String.format(java.util.Locale.ROOT, "%.2f", area(shape));
            case List<?> list -> "a list of " + list.size() + " element(s)";
            default -> "something else: " + value.getClass().getSimpleName();
        };
    }

    /**
     * Mixes constant labels and patterns on an {@code Integer} selector. Since this second
     * preview the constant {@code 0} has to appear before the guarded pattern of the same type.
     */
    public static String sign(Integer number) {
        return switch (number) {
            case 0 -> "zero";
            case Integer i && i > 0 -> "positive";
            case Integer i -> "negative";
        };
    }

    /** Without {@code case null} a pattern switch still rejects null with a NullPointerException. */
    public static String withoutCaseNull(Object value) {
        return switch (value) {
            case String s -> "string " + s;
            default -> "other";
        };
    }

    /** A parenthesized guarded pattern inside {@code instanceof} (Java 18 preview syntax). */
    public static boolean isShortWord(Object value) {
        return value instanceof (String s && s.length() <= 4 && !s.isBlank());
    }

    /**
     * Classic statement form: patterns also work in switch statements with colons. An
     * enhanced switch statement must be exhaustive too, which the sealed {@link Shape} makes it.
     * The result goes through a local variable on purpose: whether code after an exhaustive
     * switch statement counts as reachable changed between the previews and Java 21, and this
     * shape compiles the same way on every version.
     */
    public static String kind(Shape shape) {
        String kind = "unknown";
        switch (shape) {
            case Circle c:
                kind = "round";
                break;
            // Falling through into a pattern that binds a variable is an error, so each
            // binding case gets its own body.
            case Square s:
                kind = "angular";
                break;
            case Rectangle r:
                kind = "angular";
                break;
        }
        return kind;
    }

    /** Prints the walkthrough. */
    public static void demo(PrintStream out) {
        out.println("[PREVIEW in Java 18, JEP 420 (2nd preview)] pattern matching for switch");
        List<Shape> shapes = List.of(new Circle(1), new Square(2), new Rectangle(2, 3));
        for (Shape shape : shapes) {
            out.println(shape + " -> area " + String.format(java.util.Locale.ROOT, "%.2f", area(shape)) + ", " + kind(shape));
        }
        for (Object value : new Object[] {null, "", "pattern", 7, 1000, new Square(3), List.of(1, 2), 2.5}) {
            out.println("describe(" + value + ") = " + describe(value));
        }
        out.println("sign(0) = " + sign(0) + ", sign(5) = " + sign(5) + ", sign(-5) = " + sign(-5));
        out.println("isShortWord(\"java\") = " + isShortWord("java") + ", isShortWord(\"preview\") = " + isShortWord("preview"));
        try {
            withoutCaseNull(null);
        } catch (NullPointerException e) {
            out.println("switch without case null on null -> NullPointerException");
        }
    }

    /** Runs the demo on the console (needs --enable-preview). */
    public static void main(String[] args) {
        demo(System.out);
    }
}
