package com.tutorials.java9.varhandles;

import java.io.PrintStream;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

/**
 * Enhanced method handles (JEP 274, Standard in Java 9): new combinators in
 * {@link MethodHandles} for building small programs out of method handles, mostly used by
 * language runtimes, code generators and the JDK itself (string concatenation, lambdas).
 *
 * <p>New in Java 9, shown here: {@code arrayLength}, {@code arrayConstructor}, {@code zero},
 * {@code empty}, {@code countedLoop}, {@code tryFinally}, plus
 * {@code MethodHandles.privateLookupIn} (deep reflection that respects module boundaries) and
 * {@code Lookup.findVarHandle} (see {@link VarHandleExample}).
 *
 * <p>A method handle is a typed, directly executable reference to a method, constructor or field;
 * invoking one with {@code invoke}/{@code invokeExact} is checked against its {@link MethodType}.
 *
 * @author Animesh Kumar Dubey
 */
public final class MethodHandlesExample {

    private MethodHandlesExample() {
    }

    /**
     * Target used by the counted loop: body(i, acc) = acc + i * i.
     *
     * @param i the loop counter
     * @param acc the accumulator
     * @return the new accumulator
     */
    public static int squareStep(int i, int acc) {
        return acc + i * i;
    }

    /**
     * arrayConstructor + arrayLength.
     *
     * @param size array size
     * @return the length read back from a String[] created through method handles
     * @throws Throwable if invocation fails (method handles declare Throwable)
     */
    public static int arrayHandles(int size) throws Throwable {
        MethodHandle newArray = MethodHandles.arrayConstructor(String[].class); // (int)String[]
        MethodHandle length = MethodHandles.arrayLength(String[].class);         // (String[])int
        Object array = newArray.invoke(size);
        return (int) length.invoke(array);
    }

    /**
     * countedLoop: sum of squares 0..n-1 as a method-handle "program".
     *
     * @param n iterations
     * @return 0^2 + 1^2 + ... + (n-1)^2
     * @throws Throwable if invocation fails
     */
    public static int sumOfSquaresLoop(int n) throws Throwable {
        MethodHandle iterations = MethodHandles.identity(int.class);           // (int n) -> n
        MethodHandle init = MethodHandles.zero(int.class);                      // () -> 0, new in 9
        MethodHandle body = MethodHandles.lookup().findStatic(MethodHandlesExample.class, "squareStep",
                MethodType.methodType(int.class, int.class, int.class));        // (acc, i) order: see below
        // countedLoop calls body(v, i, ...) where v is the loop variable and i the counter; our
        // squareStep takes (i, acc), so swap the arguments with permuteArguments.
        MethodHandle swapped = MethodHandles.permuteArguments(body,
                MethodType.methodType(int.class, int.class, int.class), 1, 0);
        MethodHandle loop = MethodHandles.countedLoop(iterations, init, MethodHandles.dropArguments(swapped, 2, int.class));
        return (int) loop.invoke(n);
    }

    /**
     * tryFinally: the cleanup handle always runs, like a finally block.
     *
     * @param fail whether the target should throw
     * @return a log of what ran
     * @throws Throwable never escapes for fail=false; IllegalStateException for fail=true is caught
     */
    public static String tryFinally(boolean fail) throws Throwable {
        StringBuilder log = new StringBuilder();
        MethodHandle target = MethodHandles.lookup().findStatic(MethodHandlesExample.class, fail ? "boom" : "ok",
                MethodType.methodType(String.class, StringBuilder.class));
        MethodHandle cleanup = MethodHandles.lookup().findStatic(MethodHandlesExample.class, "cleanup",
                MethodType.methodType(String.class, Throwable.class, String.class, StringBuilder.class));
        MethodHandle guarded = MethodHandles.tryFinally(target, cleanup);
        try {
            return (String) guarded.invoke(log) + " | " + log;
        } catch (IllegalStateException e) {
            return "threw " + e.getMessage() + " | " + log;
        }
    }

    /** Target that succeeds. */
    private static String ok(StringBuilder log) {
        log.append("target ");
        return "result";
    }

    /** Target that fails. */
    private static String boom(StringBuilder log) {
        log.append("target ");
        throw new IllegalStateException("boom");
    }

    /** Cleanup receives the throwable (or null), the result and the arguments. */
    private static String cleanup(Throwable t, String result, StringBuilder log) {
        log.append("cleanup(").append(t == null ? "no error" : "error").append(")");
        return result;
    }

    /**
     * empty() returns the zero value of its return type; asType(void) discards a result.
     *
     * <p>Note: {@code MethodHandles.dropReturn} only arrived in Java 16, so on Java 9 the way to
     * throw a result away is {@code asType} with a {@code void} return type (shown here).
     *
     * @return what the handles return
     * @throws Throwable if invocation fails
     */
    public static String emptyAndDiscard() throws Throwable {
        MethodHandle empty = MethodHandles.empty(MethodType.methodType(String.class, int.class)); // returns null
        MethodHandle length = MethodHandles.lookup().findVirtual(String.class, "length", MethodType.methodType(int.class));
        // asType to a void return adapts the handle so its int result is silently dropped.
        MethodHandle discard = length.asType(MethodType.methodType(void.class, String.class)); // (String)void
        discard.invoke("ignored");
        return "empty(int) returns " + empty.invoke(7) + ", asType(void) type " + discard.type();
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("== Enhanced method handles (JEP 274, Standard in Java 9) ==");
        try {
            out.println("arrayConstructor + arrayLength(4) = " + arrayHandles(4));
            out.println("countedLoop sum of squares 0..4 = " + sumOfSquaresLoop(5));
            out.println("tryFinally ok:   " + tryFinally(false));
            out.println("tryFinally fail: " + tryFinally(true));
            out.println(emptyAndDiscard());
        } catch (Throwable t) {
            out.println("unexpected: " + t);
        }
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
