package com.tutorials.java12.switchexpressions;

import java.io.PrintStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Switch expressions, FIRST PREVIEW (JEP 325, Java 12). Compile and run with
 * {@code --enable-preview} on JDK 12 exactly.
 *
 * <p>The classic {@code switch} is a statement with "fall-through": forget a {@code break} and the
 * next case runs too, and producing a value means assigning a variable in every case. JEP 325
 * proposes four changes, all shown here:
 * <ol>
 *   <li><b>Arrow labels</b> {@code case X -> ...}: no fall-through; the right side is an expression,
 *       a block or a {@code throw}. Arrow labels work in switch statements too.</li>
 *   <li><b>Several labels per case</b>: {@code case SATURDAY, SUNDAY -> ...}.</li>
 *   <li><b>switch as an expression</b>: {@code int n = switch (day) { ... };} It must be
 *       exhaustive: every possible value needs a case (for an enum, all constants or a
 *       {@code default}; for int or String, a {@code default}).</li>
 *   <li><b>{@code break} with a value</b> (Java 12 ONLY): inside a block or an old-style
 *       {@code case X:} group, {@code break value;} hands the value to the switch expression.
 *       Java 13 (JEP 354) replaced this with {@code yield value;}, so this file does not compile
 *       on any other JDK, preview or not.</li>
 * </ol>
 *
 * <p>Status: Preview (JEP 325, 1st preview in Java 12; 2nd preview with {@code yield} in 13,
 * standard in 14).
 *
 * @author Animesh Kumar Dubey
 */
public final class SwitchExpressionsExample {

    private SwitchExpressionsExample() {
    }

    /**
     * Days of the week, the classic switch example.
     *
     * @author Animesh Kumar Dubey
     */
    public enum Day {
        /** Monday. */
        MONDAY,
        /** Tuesday. */
        TUESDAY,
        /** Wednesday. */
        WEDNESDAY,
        /** Thursday. */
        THURSDAY,
        /** Friday. */
        FRIDAY,
        /** Saturday. */
        SATURDAY,
        /** Sunday. */
        SUNDAY
    }

    /**
     * Arrow labels, several labels per case, and a switch used as an expression.
     *
     * <p>No {@code default}: all seven constants are covered, so the compiler accepts it as
     * exhaustive (and inserts a hidden default that throws if the enum later gains a constant
     * and this class is not recompiled).
     */
    public static int letters(Day day) {
        return switch (day) {
            case MONDAY, FRIDAY, SUNDAY -> 6;
            case TUESDAY -> 7;
            case THURSDAY, SATURDAY -> 8;
            case WEDNESDAY -> 9;
        };
    }

    /**
     * A block on the right of an arrow. In Java 12 the block hands back its value with
     * {@code break <value>} (Java 13 and later spell it {@code yield}).
     */
    public static String classify(int n) {
        return switch (n) {
            case 0 -> "zero";
            case 1, 2, 3 -> "small";
            default -> {
                String size = n < 0 ? "negative" : "large";
                String result = size + " (" + n + ")";
                break result;
            }
        };
    }

    /**
     * A switch expression with old-style {@code case X:} labels: every group must end by giving a
     * value with {@code break <value>} (or by throwing). Fall-through still exists in this form.
     */
    public static int commandCode(String command) {
        int code = switch (command) {
            case "start":
            case "run":
                break 1;
            case "stop":
                break 2;
            default:
                break -1;
        };
        return code;
    }

    /** Exhaustive by listing every constant across two cases: the result is a boolean expression. */
    public static boolean isWeekend(Day day) {
        return switch (day) {
            case SATURDAY, SUNDAY -> true;
            case MONDAY, TUESDAY, WEDNESDAY, THURSDAY, FRIDAY -> false;
        };
    }

    /**
     * Converts a 1-based day number. {@code throw} is allowed on the right of an arrow, so values
     * that must never occur fail from inside the switch expression.
     *
     * @throws IllegalArgumentException for numbers outside 1..7
     */
    public static Day dayOf(int number) {
        return switch (number) {
            case 1 -> Day.MONDAY;
            case 2 -> Day.TUESDAY;
            case 3 -> Day.WEDNESDAY;
            case 4 -> Day.THURSDAY;
            case 5 -> Day.FRIDAY;
            case 6 -> Day.SATURDAY;
            case 7 -> Day.SUNDAY;
            default -> throw new IllegalArgumentException("no day number " + number);
        };
    }

    /**
     * Arrow labels in a switch STATEMENT: no value is produced, and no case falls through into the
     * next one, so there is no {@code break} to forget. A statement need not be exhaustive.
     */
    public static List<String> plan(Day day) {
        List<String> steps = new ArrayList<>();
        switch (day) {
            case SATURDAY, SUNDAY -> steps.add("rest");
            case FRIDAY -> {
                steps.add("work");
                steps.add("celebrate");
            }
            default -> steps.add("work");
        }
        return steps;
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("[PREVIEW in Java 12, JEP 325] switch expressions (1st preview, break-with-value)");
        for (Day day : Day.values()) {
            out.println(day + ": letters=" + letters(day) + " weekend=" + isWeekend(day) + " plan=" + plan(day));
        }
        out.println("classify: 0=" + classify(0) + ", 2=" + classify(2) + ", 40=" + classify(40) + ", -5=" + classify(-5));
        out.println("commandCode: start=" + commandCode("start") + ", run=" + commandCode("run")
                + ", stop=" + commandCode("stop") + ", jump=" + commandCode("jump"));
        out.println("dayOf(6) = " + dayOf(6));
        try {
            dayOf(8);
        } catch (IllegalArgumentException e) {
            out.println("dayOf(8) threw: " + e.getMessage());
        }
    }

    /** Runs the demo on the console: {@code java --enable-preview -cp target/classes ...}. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
