package com.tutorials.java23.preview.scopedvalues;

import java.io.IOException;
import java.io.PrintStream;
import java.util.NoSuchElementException;
import java.util.concurrent.StructuredTaskScope;

/**
 * Scoped values (JEP 481, <strong>third PREVIEW in Java 23</strong>; JEP 446 in 21, JEP 464 in 22,
 * final in Java 25): share an immutable value with everything a piece of code calls, for a bounded
 * time, without passing it as a parameter.
 *
 * <p>The classic tool for "implicit context" (current user, request id, transaction) is
 * {@link ThreadLocal}: mutable from anywhere, unbounded lifetime (forget {@code remove()} and it
 * leaks between pooled tasks), and expensive to inherit into child threads. A {@link ScopedValue}
 * is bound for the duration of one call, read-only inside it, unbound automatically afterwards,
 * and cheaply inherited by subtasks forked in a {@link StructuredTaskScope}.
 *
 * <p><b>What changed in this third preview:</b> the operation passed to {@code call} is now a
 * {@link ScopedValue.CallableOp}{@code <T, X extends Throwable>} instead of a
 * {@link java.util.concurrent.Callable}. {@code Callable.call()} is declared
 * {@code throws Exception}, so every {@code where(...).call(...)} used to force callers to catch
 * {@code Exception}. With {@code CallableOp} the compiler infers the exact exception type: none for
 * a lambda that throws nothing, {@link IOException} for one that throws only that. The
 * {@code Supplier}-based shortcuts {@code getWhere} and {@code Carrier.get(Supplier)} were removed;
 * use {@code callWhere} or {@code where(...).call(...)}.
 *
 * @author Animesh Kumar Dubey
 */
public final class ScopedValuesExample {

    /** Marker printed by the demo. */
    public static final String STATUS = "[PREVIEW in Java 23 (third preview), JEP 481]";

    /** The current request's user; conventionally a static final field in upper case. */
    public static final ScopedValue<String> USER = ScopedValue.newInstance();

    /** A second value, to show binding several at once with a chained {@code where}. */
    public static final ScopedValue<String> REQUEST_ID = ScopedValue.newInstance();

    private ScopedValuesExample() {
    }

    /**
     * Deep inside the call chain: reads the context without receiving it as a parameter.
     *
     * @return a greeting for the bound user, or for "anonymous" when unbound
     */
    public static String greetCurrentUser() {
        // orElse() lets code work both inside and outside a binding.
        return "hello " + USER.orElse("anonymous");
    }

    /**
     * Binds two values for one call with a chained {@code where}, then reads both.
     *
     * @param user the user
     * @param requestId the request id
     * @return what the inner code saw
     */
    public static String handleRequest(String user, String requestId) {
        // No try/catch: the lambda throws nothing, so the inferred exception type is unchecked.
        // In Java 21/22 this same call would not compile without handling Exception.
        return ScopedValue.where(USER, user)
                .where(REQUEST_ID, requestId)
                .call(() -> greetCurrentUser() + " [" + REQUEST_ID.get() + "]");
    }

    /**
     * Rebinding: an inner binding shadows the outer value only for the nested call.
     *
     * @return "outer=alice inner=admin back=alice"
     */
    public static String rebind() {
        return ScopedValue.where(USER, "alice").call(() -> {
            String outer = USER.get();
            // callWhere(key, value, op): static shortcut for where(key, value).call(op).
            String inner = ScopedValue.callWhere(USER, "admin", USER::get);
            String back = USER.get(); // the outer binding is restored automatically
            return "outer=" + outer + " inner=" + inner + " back=" + back;
        });
    }

    /**
     * Pretends to read a per-user config file; fails for user "nobody".
     *
     * @return the config text
     * @throws IOException for user "nobody"
     */
    static String loadConfig() throws IOException {
        if (USER.get().equals("nobody")) {
            throw new IOException("no config for nobody");
        }
        return "config of " + USER.get();
    }

    /**
     * A checked exception passes through {@code call} with its exact type: the method declares
     * {@code throws IOException}, not {@code throws Exception}.
     *
     * @param user user to bind
     * @return the config
     * @throws IOException from {@link #loadConfig()}
     */
    public static String configFor(String user) throws IOException {
        // CallableOp<String, IOException> is inferred from the method reference.
        return ScopedValue.where(USER, user).call(ScopedValuesExample::loadConfig);
    }

    /**
     * Reading an unbound scoped value with {@code get()} throws {@link NoSuchElementException}.
     *
     * @return "isBound=false get() -> NoSuchElementException"
     */
    public static String readUnbound() {
        try {
            USER.get();
            return "unexpected";
        } catch (NoSuchElementException e) {
            return "isBound=" + USER.isBound() + " get() -> NoSuchElementException";
        }
    }

    /**
     * Subtasks forked inside a {@link StructuredTaskScope} see the parent's bindings.
     *
     * @param user user to bind
     * @return what two child virtual threads read
     * @throws Exception if the scope fails (the lambda throws two checked exception types, so
     *     their common supertype {@code Exception} is inferred)
     */
    public static String inheritedByForkedSubtasks(String user) throws Exception {
        return ScopedValue.where(USER, user).call(() -> {
            try (var scope = new StructuredTaskScope.ShutdownOnFailure()) {
                var a = scope.fork(() -> "child A sees " + USER.get());
                var b = scope.fork(() -> "child B sees " + USER.get());
                scope.join().throwIfFailed();
                return a.get() + ", " + b.get();
            }
        });
    }

    /**
     * Prints the walkthrough.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Scoped values " + STATUS + " ==");
        out.println("outside any binding: " + greetCurrentUser());
        out.println("handleRequest(\"bob\", \"r-17\") -> " + handleRequest("bob", "r-17"));
        out.println("after the call: " + greetCurrentUser() + " (binding ended)");
        out.println("rebind: " + rebind());
        try {
            out.println("configFor(\"carol\") = " + configFor("carol"));
            configFor("nobody");
        } catch (IOException e) {
            out.println("configFor(\"nobody\") -> IOException: " + e.getMessage());
        }
        try {
            out.println("structured subtasks: " + inheritedByForkedSubtasks("dave"));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        out.println("unbound: " + readUnbound());
    }

    /**
     * Runs the demo on the console.
     *
     * @param args unused
     */
    public static void main(String[] args) {
        demo(System.out);
    }
}
