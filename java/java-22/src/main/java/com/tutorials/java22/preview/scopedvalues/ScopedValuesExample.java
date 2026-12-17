package com.tutorials.java22.preview.scopedvalues;

import java.io.PrintStream;
import java.util.NoSuchElementException;
import java.util.concurrent.StructuredTaskScope;

/**
 * Scoped values (JEP 464, <strong>second PREVIEW in Java 22</strong>, unchanged from JEP 446 in Java 21): share an immutable value with
 * everything a piece of code calls, for a bounded time, without passing it as a parameter.
 *
 * <p>The classic tool for "implicit context" (current user, request id, transaction) is
 * {@link ThreadLocal}. It has three problems that matter with millions of virtual threads:
 * it is mutable ({@code set} anywhere), its lifetime is unbounded (forget {@code remove()} and
 * it leaks), and inheritance copies the whole map into each child thread. A {@link ScopedValue}:
 * <ul>
 *   <li>is bound with {@code ScopedValue.where(KEY, value).run(...)} (or {@code .call(...)}) and is
 *       visible only while that call runs, then automatically unbound;</li>
 *   <li>is read with {@code KEY.get()} and cannot be changed, only <em>rebound</em> for a nested call;</li>
 *   <li>is inherited cheaply by subtasks forked in a {@link StructuredTaskScope}.</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public final class ScopedValuesExample {

    /** Marker printed by the demo. */
    public static final String STATUS = "[PREVIEW in Java 22 (second preview), JEP 464]";

    /** The current request's user; conventionally a static final field in upper case. */
    public static final ScopedValue<String> USER = ScopedValue.newInstance();

    private ScopedValuesExample() {
    }

    /**
     * Deep inside the call chain: reads the user without having received it as a parameter.
     *
     * @return a greeting for the bound user, or for "anonymous" when unbound
     */
    public static String greetCurrentUser() {
        // isBound() / orElse() let code work both inside and outside a binding.
        return "hello " + USER.orElse("anonymous");
    }

    /**
     * Runs {@link #greetCurrentUser()} with {@code user} bound.
     *
     * @param user the user to bind
     * @return the greeting computed inside the binding
     */
    public static String handleRequest(String user) {
        String[] result = new String[1];
        // where(...) creates a Carrier; run(...) binds the value for the duration of the lambda.
        ScopedValue.where(USER, user).run(() -> result[0] = greetCurrentUser());
        return result[0];
    }

    /**
     * Rebinding: an inner {@code where} shadows the outer value only for the nested call.
     *
     * @return "outer=alice inner=admin back=alice"
     * @throws Exception from {@code Carrier.call} (declared as Exception in Java 21 and 22)
     */
    public static String rebind() throws Exception {
        return ScopedValue.where(USER, "alice").call(() -> {
            String outer = USER.get();
            String inner = ScopedValue.where(USER, "admin").call(USER::get);
            String back = USER.get(); // the outer binding is restored automatically
            return "outer=" + outer + " inner=" + inner + " back=" + back;
        });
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
     * @throws Exception if the scope fails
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
        out.println("handleRequest(\"bob\") -> " + handleRequest("bob"));
        out.println("after the call: " + greetCurrentUser() + " (binding ended)");
        try {
            out.println("rebind: " + rebind());
            out.println("structured subtasks: " + inheritedByForkedSubtasks("carol"));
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
