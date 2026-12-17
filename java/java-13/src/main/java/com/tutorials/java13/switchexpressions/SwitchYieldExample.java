package com.tutorials.java13.switchexpressions;

import java.io.PrintStream;

/**
 * Switch expressions, SECOND PREVIEW (JEP 354, Java 13): {@code yield} replaces Java 12's
 * {@code break value}. Compile and run with {@code --enable-preview} on JDK 13 exactly.
 *
 * <p>Java 12's first preview (JEP 325) let a block inside a switch expression return its value
 * with {@code break value;}. Feedback showed that overloading {@code break} (which also exits loops
 * and labelled blocks) was confusing, so JEP 354 introduces the statement {@code yield value;}:
 * <ul>
 *   <li>In an arrow arm with a block: {@code case X -> { ...; yield result; }}</li>
 *   <li>In an old-style colon group: {@code case X: ...; yield result;}</li>
 *   <li>{@code break} can no longer carry a value, and a switch expression cannot be left with
 *       {@code break}, {@code continue} or {@code return}.</li>
 *   <li>{@code yield} is a <i>restricted identifier</i>, not a keyword: variables named yield
 *       still compile, but calling a method named {@code yield} needs a qualifier
 *       ({@code Thread.yield()} still works).</li>
 * </ul>
 * Everything else (arrow labels, several labels per case, exhaustiveness) is unchanged from
 * Java 12. Java 14 made this exact form standard (JEP 361).
 *
 * <p>Status: Preview (JEP 354, 2nd preview in Java 13; standard in 14).
 *
 * @author Animesh Kumar Dubey
 */
public final class SwitchYieldExample {

    private SwitchYieldExample() {
    }

    /**
     * Sizes of T-shirts.
     *
     * @author Animesh Kumar Dubey
     */
    public enum Size {
        /** Small. */
        S,
        /** Medium. */
        M,
        /** Large. */
        L,
        /** Extra large. */
        XL
    }

    /** Arrow arms with a block that ends in {@code yield}. */
    public static int priceInCents(Size size, boolean member) {
        return switch (size) {
            case S, M -> 1500;
            case L -> 1700;
            case XL -> {
                int base = 1900;
                int discount = member ? 200 : 0;
                yield base - discount; // the block's value
            }
        };
    }

    /** Colon-style groups in a switch expression: each group ends with {@code yield} (or throws). */
    public static String httpStatusText(int status) {
        return switch (status) {
            case 200:
                yield "OK";
            case 301:
            case 302:
                // fall-through still exists in colon form: 301 continues into 302's group
                yield "Redirect";
            case 404:
                yield "Not Found";
            default:
                if (status >= 500) {
                    yield "Server Error";
                }
                yield "Other";
        };
    }

    /** A switch expression as a method argument: it is just an expression. */
    public static String describe(Size size) {
        return String.join(" ", "size", size.name(), "is", switch (size) {
            case S -> "small";
            case M -> "medium";
            case L, XL -> "large";
        });
    }

    /** A variable named {@code yield} still compiles: yield is only restricted, not reserved. */
    public static int countYield() {
        int yield = 3; // legal, though not recommended
        return yield * 2;
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("[PREVIEW in Java 13, JEP 354] switch expressions with yield (2nd preview)");
        for (Size size : Size.values()) {
            out.println(size + ": price=" + priceInCents(size, false) + " member=" + priceInCents(size, true)
                    + " | " + describe(size));
        }
        for (int status : new int[] {200, 301, 302, 404, 503, 418}) {
            out.println(status + " -> " + httpStatusText(status));
        }
        out.println("int yield = 3; yield * 2 = " + countYield());
    }

    /** Runs the demo on the console: {@code java --enable-preview -cp target/classes ...}. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
