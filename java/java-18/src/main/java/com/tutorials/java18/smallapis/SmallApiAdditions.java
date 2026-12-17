package com.tutorials.java18.smallapis;

import java.io.PrintStream;
import java.security.Principal;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.Callable;
import javax.lang.model.SourceVersion;
import javax.security.auth.Subject;

/**
 * Smaller Java 18 API additions (Standard) that do not need a lesson of their own.
 *
 * <ul>
 *   <li>{@link Duration#isPositive()}: the missing partner of {@code isNegative()} and
 *       {@code isZero()}; "strictly greater than zero" without {@code compareTo}.</li>
 *   <li>{@link Subject#callAs} and {@link Subject#current()}: replacements for
 *       {@code Subject.doAs} / {@code getSubject(AccessControlContext)}, which depend on the
 *       Security Manager machinery that is being removed (JEP 411). {@code callAs} takes a
 *       plain {@link Callable}; inside it {@code current()} returns the subject.</li>
 *   <li>{@link SourceVersion#valueOf(Runtime.Version)} and {@link SourceVersion#runtimeVersion()}:
 *       convert between the annotation-processing view of a release and {@link Runtime.Version}.</li>
 *   <li>Security Manager: since Java 18 the {@code java.security.manager} property defaults to
 *       "disallow", so {@code System.setSecurityManager(...)} throws
 *       {@link UnsupportedOperationException} unless the JVM was started with
 *       {@code -Djava.security.manager=allow}.</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public final class SmallApiAdditions {

    /** A minimal principal so a {@link Subject} has something to carry. */
    public record UserPrincipal(String name) implements Principal {
        /** {@link Principal} asks for {@code getName()}; the record accessor is {@code name()}. */
        @Override
        public String getName() {
            return name;
        }
    }

    private SmallApiAdditions() {
    }

    /** Duration.isPositive(): true only for a strictly positive length. */
    public static boolean isPositive(Duration duration) {
        return duration.isPositive();
    }

    /** Runs {@code action} "as" a subject holding one user principal (Java 18 {@code callAs}). */
    public static <T> T runAs(String user, Callable<T> action) throws Exception {
        Subject subject = new Subject(true, Set.of(new UserPrincipal(user)), Set.of(), Set.of());
        // callAs wraps a checked exception from the action in CompletionException.
        return Subject.callAs(subject, action);
    }

    /** Name of the principal of {@link Subject#current()}, or "(no subject)" outside callAs. */
    public static String currentUser() {
        Subject current = Subject.current();
        if (current == null) {
            return "(no subject)";
        }
        return current.getPrincipals(UserPrincipal.class).iterator().next().getName();
    }

    /** {@code SourceVersion} for a feature release number, via {@code Runtime.Version}. */
    public static SourceVersion sourceVersionOf(String release) {
        return SourceVersion.valueOf(Runtime.Version.parse(release));
    }

    /** Tries to install a Security Manager; returns the exception name (Java 18: UnsupportedOperationException). */
    @SuppressWarnings("removal")
    public static String trySetSecurityManager() {
        try {
            System.setSecurityManager(new SecurityManager());
            // Only reached if the JVM was started with -Djava.security.manager=allow; undo it.
            System.setSecurityManager(null);
            return "installed";
        } catch (UnsupportedOperationException | SecurityException e) {
            return e.getClass().getSimpleName();
        }
    }

    /** Prints the walkthrough. */
    public static void demo(PrintStream out) {
        out.println("[STANDARD in Java 18, API] small additions");
        out.println("Duration.ofSeconds(5).isPositive()  = " + isPositive(Duration.ofSeconds(5)));
        out.println("Duration.ZERO.isPositive()          = " + isPositive(Duration.ZERO));
        out.println("Duration.ofMillis(-1).isPositive()  = " + isPositive(Duration.ofMillis(-1)));
        try {
            out.println("Subject.callAs(ada, current user)  = " + runAs("ada", SmallApiAdditions::currentUser));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        out.println("Subject.current() outside callAs   = " + currentUser());
        SourceVersion v18 = sourceVersionOf("18");
        out.println("SourceVersion.valueOf(Version 18)  = " + v18);
        out.println("RELEASE_18.runtimeVersion()        = " + v18.runtimeVersion());
        out.println("System.setSecurityManager(...)     -> " + trySetSecurityManager());
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
