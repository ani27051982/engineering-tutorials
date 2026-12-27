package com.tutorials.java14.switchexpressions;

import java.io.PrintStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Switch expressions become STANDARD in Java 14 (JEP 361): no {@code --enable-preview} needed.
 *
 * <p>After two previews (JEP 325 in Java 12 with {@code break value}, JEP 354 in Java 13 with
 * {@code yield}), Java 14 makes the Java 13 form final, unchanged. Everything this class shows is
 * plain Java from 14 on:
 * <ul>
 *   <li><b>Arrow labels</b> {@code case X -> ...}: the right side is an expression, a block or a
 *       {@code throw}, and control never falls through into the next case.</li>
 *   <li><b>Several labels per case</b>: {@code case SATURDAY, SUNDAY -> ...}.</li>
 *   <li><b>switch as an expression</b> that produces a value and must be exhaustive: for an enum,
 *       either every constant or a {@code default}; for int and String, a {@code default}.</li>
 *   <li><b>{@code yield value;}</b> hands the value out of a block (arrow form) or out of an
 *       old-style colon group (where fall-through still exists).</li>
 * </ul>
 * What switch still does NOT do in 14: patterns in case labels and {@code case null} (both came
 * with pattern matching for switch, standard in Java 21). A {@code null} selector still throws
 * {@link NullPointerException}.
 *
 * <p>Status: Standard (JEP 361, Java 14).
 *
 * @author Animesh Kumar Dubey
 */
public final class SwitchExpressionsExample {

    private SwitchExpressionsExample() {
    }

    /**
     * Ticket classes on a train, used for the enum examples.
     *
     * @author Animesh Kumar Dubey
     */
    public enum Ticket {
        /** Second class. */
        SECOND,
        /** First class. */
        FIRST,
        /** Sleeper berth. */
        SLEEPER,
        /** Free pass for staff. */
        STAFF
    }

    /**
     * An exhaustive enum switch without {@code default}: every constant is listed, so the compiler
     * accepts it, and adding a constant later turns this method into a compile error (a useful
     * reminder) instead of silently taking a default branch.
     */
    public static int priceInCents(Ticket ticket) {
        return switch (ticket) {
            case SECOND -> 1_200;
            case FIRST -> 2_900;
            case SLEEPER -> 4_500;
            case STAFF -> 0;
        };
    }

    /**
     * A block on the right of an arrow, ending with {@code yield}: compute, then hand the result out.
     *
     * @throws IllegalArgumentException for a negative distance (a {@code throw} arm)
     */
    public static int fareInCents(Ticket ticket, int kilometres) {
        return switch (ticket) {
            case STAFF -> 0;
            case SECOND, FIRST, SLEEPER -> {
                if (kilometres < 0) {
                    throw new IllegalArgumentException("distance must be >= 0, was " + kilometres);
                }
                int perKm = ticket == Ticket.SECOND ? 10 : 25; // cents per kilometre
                yield priceInCents(ticket) + perKm * kilometres;
            }
        };
    }

    /**
     * A switch expression over a String with old-style colon labels. Each group must end with
     * {@code yield} (or throw); "PATCH" deliberately falls through into "POST"'s group.
     */
    public static String httpVerbKind(String verb) {
        return switch (verb) {
            case "GET":
            case "HEAD":
                yield "safe";
            case "PUT":
            case "DELETE":
                yield "idempotent"; // sending it twice has the same effect as sending it once
            case "PATCH":
            case "POST":
                yield "not idempotent";
            default:
                yield "unknown";
        };
    }

    /**
     * Arrow labels in a switch STATEMENT: no value, no fall-through, no forgotten {@code break}.
     * A statement does not have to be exhaustive (SECOND has no case and nothing happens).
     */
    public static List<String> perks(Ticket ticket) {
        List<String> perks = new ArrayList<>();
        switch (ticket) {
            case FIRST, SLEEPER -> perks.add("lounge");
            case STAFF -> {
                perks.add("lounge");
                perks.add("any train");
            }
            default -> { } // an empty block: explicitly "nothing"
        }
        return perks;
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("[STANDARD in Java 14, JEP 361] switch expressions (no --enable-preview needed)");
        for (Ticket ticket : Ticket.values()) {
            out.println(ticket + ": price=" + priceInCents(ticket) + " fare(100km)=" + fareInCents(ticket, 100)
                    + " perks=" + perks(ticket));
        }
        for (String verb : List.of("GET", "PATCH", "POST", "TRACE")) {
            out.println(verb + " -> " + httpVerbKind(verb));
        }
        try {
            fareInCents(Ticket.FIRST, -1);
        } catch (IllegalArgumentException e) {
            out.println("fareInCents(FIRST, -1) threw: " + e.getMessage());
        }
        try {
            priceInCents(null);
        } catch (NullPointerException e) {
            out.println("switch on null still throws NullPointerException");
        }
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
