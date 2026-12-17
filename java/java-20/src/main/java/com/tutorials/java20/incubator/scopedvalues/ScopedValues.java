package com.tutorials.java20.incubator.scopedvalues;

import java.io.PrintStream;
import java.util.NoSuchElementException;
import java.util.concurrent.Future;
import jdk.incubator.concurrent.ScopedValue;
import jdk.incubator.concurrent.StructuredTaskScope;

/**
 * JEP 429 (INCUBATOR in Java 20, module {@code jdk.incubator.concurrent}): scoped values.
 *
 * <p>Frameworks often need to pass context (the current user, a transaction, a request id)
 * through code they do not control, without adding a parameter to every method. The classic
 * tool is {@link ThreadLocal}, which has three problems: anyone can {@code set} it at any time
 * (unconstrained mutability), a forgotten {@code remove} leaks the value to the next task on
 * a pooled thread (unbounded lifetime), and inheriting it into child threads copies the whole
 * map (expensive with millions of virtual threads).
 *
 * <p>A <b>scoped value</b> is bound to a value for the duration of one method call, and is
 * immutable within it:
 * <ul>
 *   <li>{@code ScopedValue.newInstance()} creates the key, usually a {@code static final}
 *       field;</li>
 *   <li>{@code ScopedValue.where(KEY, value, runnable)} (or a {@code Callable}) runs code with
 *       the binding; {@code where(KEY, value).where(OTHER, v2).run(...)} binds several;</li>
 *   <li>{@code KEY.get()} reads it anywhere below in the call stack; unbound it throws
 *       {@link NoSuchElementException}; {@code isBound()} / {@code orElse(default)} ask
 *       politely;</li>
 *   <li>a nested {@code where} on the same key <em>rebinds</em> it for the inner call only;
 *       there is no {@code set};</li>
 *   <li>subtasks forked in a {@link StructuredTaskScope} inherit the bindings cheaply (new in
 *       Java 20, JEP 437); ordinary new threads do not.</li>
 * </ul>
 * Incubator: compile and run with {@code --add-modules jdk.incubator.concurrent} (and
 * {@code --enable-preview} for the virtual threads the task scope uses). Java 21 moved it to
 * {@code java.lang.ScopedValue} as a preview; it became final in Java 25.
 *
 * @author Animesh Kumar Dubey
 */
public final class ScopedValues {

    /** The "current user" of a request: the classic scoped-value use case. */
    public static final ScopedValue<String> USER = ScopedValue.newInstance();

    /** A second key, to show binding several values at once. */
    public static final ScopedValue<String> REQUEST_ID = ScopedValue.newInstance();

    private ScopedValues() {
    }

    /** Deep inside the call stack: reads the binding without receiving it as a parameter. */
    static String auditLine(String action) {
        return USER.get() + " did " + action + " (request " + REQUEST_ID.orElse("none") + ")";
    }

    /** A "request handler": binds the user for the duration of the call and returns its result. */
    public static String handle(String user, String action) throws Exception {
        return ScopedValue.where(USER, user, () -> auditLine(action));
    }

    /** Binds two keys with a carrier: {@code where(...).where(...).call(...)}. */
    public static String handleWithRequestId(String user, String requestId, String action) throws Exception {
        return ScopedValue.where(USER, user).where(REQUEST_ID, requestId).call(() -> auditLine(action));
    }

    /** Outside any binding, get() throws NoSuchElementException; isBound() says so first. */
    public static String readUnbound() {
        if (USER.isBound()) {
            return "bound?!";
        }
        try {
            USER.get();
            return "read a value?!";
        } catch (NoSuchElementException e) {
            return "isBound=false, get() -> NoSuchElementException";
        }
    }

    /**
     * Rebinding: an inner {@code where} shadows the outer value for its own call only, and the
     * outer value is visible again afterwards. Returns "outer|inner|outer".
     */
    public static String rebinding() throws Exception {
        return ScopedValue.where(USER, "alice", () -> {
            String before = USER.get();
            String inner = ScopedValue.where(USER, "system", () -> USER.get());
            String after = USER.get();
            return before + "|" + inner + "|" + after;
        });
    }

    /** Subtasks forked in a StructuredTaskScope see the parent's bindings (Java 20). */
    public static String inheritedByStructuredSubtasks() throws Exception {
        return ScopedValue.where(USER, "bob", () -> {
            try (var scope = new StructuredTaskScope.ShutdownOnFailure()) {
                Future<String> first = scope.fork(() -> "subtask 1 sees " + USER.get());
                Future<String> second = scope.fork(() -> "subtask 2 sees " + USER.get());
                scope.join();
                scope.throwIfFailed();
                return first.resultNow() + ", " + second.resultNow();
            }
        });
    }

    /** A plain new thread does NOT inherit scoped values (unlike InheritableThreadLocal). */
    public static String notInheritedByPlainThreads() throws Exception {
        return ScopedValue.where(USER, "carol", () -> {
            boolean[] bound = new boolean[1];
            Thread thread = new Thread(() -> bound[0] = USER.isBound());
            thread.start();
            thread.join();
            return "plain thread sees a binding: " + bound[0];
        });
    }

    /** Prints the walkthrough. */
    public static void demo(PrintStream out) {
        out.println("[INCUBATOR in Java 20, JEP 429] scoped values (jdk.incubator.concurrent.ScopedValue)");
        try {
            out.println("handle(alice, login) = " + handle("alice", "login"));
            out.println("with request id      = " + handleWithRequestId("alice", "r-42", "checkout"));
            out.println("outside a binding    = " + readUnbound());
            out.println("rebinding            = " + rebinding());
            out.println("structured subtasks  = " + inheritedByStructuredSubtasks());
            out.println("plain thread         = " + notInheritedByPlainThreads());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** Runs the demo (needs --add-modules jdk.incubator.concurrent --enable-preview on JDK 20). */
    public static void main(String[] args) {
        demo(System.out);
    }
}
