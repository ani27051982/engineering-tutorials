package com.tutorials.java24.securitymanager;

import com.tutorials.java24.support.JavaLauncher;
import java.io.PrintStream;

/**
 * Permanently disable the Security Manager (JEP 486, Java 24): the Security Manager can no longer
 * be enabled, neither on the command line ({@code -Djava.security.manager=allow} or
 * {@code -Djava.security.manager}) nor at run time ({@code System.setSecurityManager}). The API
 * classes ({@code SecurityManager}, {@code AccessController}, {@code Policy}) still exist, deprecated
 * for removal, so old code compiles, but they do nothing useful any more.
 *
 * <p>Why: the Security Manager was meant to sandbox untrusted code (applets). It was rarely used
 * on the server, expensive to maintain, and every new JDK feature had to be made permission-aware.
 * It was deprecated for removal in Java 17 (JEP 411). Modern isolation uses containers, separate
 * processes and the module system.
 *
 * <p>What existing code sees in Java 24:
 * <ul>
 *   <li>{@code System.getSecurityManager()} always returns {@code null};</li>
 *   <li>{@code System.setSecurityManager(...)} throws {@link UnsupportedOperationException};</li>
 *   <li>starting the JVM with {@code -Djava.security.manager=allow} fails with an error.</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public final class SecurityManagerExample {

    private SecurityManagerExample() {
    }

    /**
     * Tries to install a Security Manager, as pre-Java-24 sandboxing code did.
     *
     * @return the exception's class name and message
     */
    @SuppressWarnings("removal") // the API is deprecated for removal; calling it is the point here
    public static String tryToInstall() {
        try {
            System.setSecurityManager(new SecurityManager());
            return "installed (would only happen before Java 24)";
        } catch (UnsupportedOperationException e) {
            return e.getClass().getSimpleName() + ": " + e.getMessage();
        }
    }

    /**
     * The current Security Manager.
     *
     * @return always "null" in Java 24
     */
    @SuppressWarnings("removal")
    public static String current() {
        return String.valueOf(System.getSecurityManager());
    }

    /**
     * Starts a child JVM with {@code -Djava.security.manager=allow}.
     *
     * @return exit code and output of the child
     */
    public static JavaLauncher.Result launchWithSecurityManagerAllowed() {
        return JavaLauncher.run("-Djava.security.manager=allow", "-version");
    }

    /**
     * Prints the walkthrough.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Security Manager permanently disabled (JEP 486, Java 24) ==");
        out.println("System.getSecurityManager() = " + current());
        out.println("System.setSecurityManager(...) -> " + tryToInstall());
        JavaLauncher.Result launch = launchWithSecurityManagerAllowed();
        out.println("java -Djava.security.manager=allow -version -> exit " + launch.exitCode());
        out.println("  says: " + (launch.allOutput().contains("Enabling a Security Manager is not supported")
                ? "Enabling a Security Manager is not supported." : "(unexpected output)"));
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
