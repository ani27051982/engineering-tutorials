package com.tutorials.java24.preview.scopedvalues;

import java.io.PrintStream;
import java.util.ArrayList;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Scoped values (JEP 487, PREVIEW in Java 24, fourth preview; standard in Java 25 as JEP 506,
 * where only {@code orElse(null)} is no longer allowed): an immutable value that is bound for the
 * duration of a method call and readable by everything that call invokes, without passing it as a
 * parameter.
 *
 * <p>The problem it solves: {@link ThreadLocal} is mutable ({@code set} anywhere), lives until
 * {@code remove} is called (leaks in thread pools), and reaches child threads only as an
 * {@link InheritableThreadLocal}, which copies its values into every child thread (expensive with
 * millions of virtual threads). A {@link ScopedValue} is bound with
 * {@code ScopedValue.where(KEY, value).run(...)}: the binding cannot be changed, it disappears when
 * {@code run} returns, and it is shared (not copied) with subtasks of a structured task scope.
 *
 * <p>Typical use: a request context (user, transaction id) set once by a web framework and read
 * deep inside the call stack.
 *
 * <p>Java 24 change: the static shortcuts {@code ScopedValue.runWhere} and {@code callWhere} were
 * removed ({@code getWhere} had already gone in Java 23); always write
 * {@code ScopedValue.where(key, value).run(...)} or {@code .call(...)}. Requires {@code --enable-preview} on JDK 24. [PREVIEW in Java 24, JEP 487]
 *
 * @author Animesh Kumar Dubey
 */
public final class ScopedValuesExample {

    /** The "context" that frameworks would bind per request. Usually a static final field. */
    public static final ScopedValue<String> CURRENT_USER = ScopedValue.newInstance();

    /** A second key, to show binding several values at once. */
    public static final ScopedValue<Integer> REQUEST_ID = ScopedValue.newInstance();

    private ScopedValuesExample() {
    }

    /**
     * Deep in the "call stack": reads the context without having it as a parameter.
     *
     * @return a log line with the current user, or "anonymous" if none is bound
     */
    public static String auditLine() {
        // orElse avoids NoSuchElementException when no binding exists.
        return "user=" + CURRENT_USER.orElse("anonymous")
                + (REQUEST_ID.isBound() ? " request=" + REQUEST_ID.get() : "");
    }

    /**
     * Handles a "request": binds the user for the duration of the call only.
     *
     * @param user who is calling
     * @return what {@link #auditLine()} saw inside the binding
     */
    public static String handle(String user) {
        // call(...) returns a value; run(...) is the Runnable variant.
        return ScopedValue.where(CURRENT_USER, user).call(ScopedValuesExample::auditLine);
    }

    /**
     * Binds two values with one carrier.
     *
     * @param user the user
     * @param requestId the request id
     * @return what {@link #auditLine()} saw
     */
    public static String handle(String user, int requestId) {
        return ScopedValue.where(CURRENT_USER, user).where(REQUEST_ID, requestId).call(ScopedValuesExample::auditLine);
    }

    /**
     * Rebinding: an inner {@code where} shadows the outer value for its own call only; the outer
     * value is visible again afterwards. Bindings form a stack, they are never mutated.
     *
     * @return the values seen in order: outer, inner, outer again
     */
    public static List<String> nestedRebinding() {
        List<String> seen = new ArrayList<>();
        ScopedValue.where(CURRENT_USER, "alice").run(() -> {
            seen.add(CURRENT_USER.get());
            ScopedValue.where(CURRENT_USER, "admin").run(() -> seen.add(CURRENT_USER.get()));
            seen.add(CURRENT_USER.get());
        });
        return seen;
    }

    /**
     * Reading an unbound scoped value with {@code get()} fails fast.
     *
     * @return the exception type's simple name
     */
    public static String readUnbound() {
        try {
            return CURRENT_USER.get();
        } catch (NoSuchElementException e) {
            return e.getClass().getSimpleName();
        }
    }

    /**
     * A plain {@code new Thread} started inside a binding does NOT see it: only structured
     * subtasks (StructuredTaskScope, a preview API, see the preview package) inherit bindings.
     *
     * @return what the plain thread saw
     * @throws InterruptedException if interrupted while joining the thread
     */
    public static String plainThreadSees() throws InterruptedException {
        AtomicReference<String> seen = new AtomicReference<>();
        Thread[] holder = new Thread[1];
        ScopedValue.where(CURRENT_USER, "alice").run(() -> {
            holder[0] = Thread.ofVirtual().start(() -> seen.set(CURRENT_USER.orElse("<unbound>")));
        });
        holder[0].join();
        return seen.get();
    }

    /**
     * Prints the walkthrough.
     *
     * @param out where to print
     * @throws IllegalStateException never in practice; wraps an unexpected interrupt
     */
    public static void demo(PrintStream out) {
        out.println("== Scoped values [PREVIEW in Java 24, JEP 487] ==");
        out.println("outside any binding: " + auditLine());
        out.println("handle(\"alice\"): " + handle("alice"));
        out.println("handle(\"bob\", 42): " + handle("bob", 42));
        out.println("after the call, binding gone: " + auditLine());
        out.println("nested rebinding: " + nestedRebinding());
        out.println("CURRENT_USER.get() unbound -> " + readUnbound());
        try {
            out.println("plain thread started inside the binding sees: " + plainThreadSees());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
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
