package com.tutorials.java17.jvmchanges;

import java.io.PrintStream;
import java.lang.module.ModuleFinder;
import java.lang.reflect.Method;

/**
 * Deprecations, removals, incubators and platform changes in Java 17, checked at run time where
 * that is reliable.
 *
 * <ul>
 *   <li><b>Deprecate the Security Manager for removal (JEP 411)</b>: {@code System.getSecurityManager},
 *       {@code setSecurityManager}, {@code java.lang.SecurityManager}, {@code AccessController} and
 *       friends are {@code @Deprecated(forRemoval=true, since="17")}; enabling it at run time prints a
 *       warning. (Permanently disabled in Java 24, JEP 486.)</li>
 *   <li><b>Deprecate the Applet API for removal (JEP 398)</b>: {@code java.applet.*},
 *       {@code javax.swing.JApplet} and {@code java.beans.AppletInitializer} are deprecated for
 *       removal (browsers dropped plugins long ago).</li>
 *   <li><b>Remove RMI Activation (JEP 407)</b>: package {@code java.rmi.activation} and the
 *       {@code rmid} tool are gone; the rest of RMI stays.</li>
 *   <li><b>Remove the experimental AOT and JIT compiler (JEP 410)</b>: {@code jaotc} and the Graal-based
 *       JIT ({@code -XX:+UseAOT}, {@code -XX:+UseJVMCICompiler} as JIT) are removed from OpenJDK.</li>
 *   <li><b>Foreign Function &amp; Memory API (JEP 412, incubator)</b> and <b>Vector API (JEP 414,
 *       second incubator)</b>: modules {@code jdk.incubator.foreign} and {@code jdk.incubator.vector}.
 *       Their APIs changed again in later releases (FFM final in 22), so only presence is checked.</li>
 *   <li><b>New macOS rendering pipeline on Metal (JEP 382)</b> and <b>macOS/AArch64 port (JEP 391)</b>:
 *       platform work, no code.</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public final class JvmChangesExample {

    private JvmChangesExample() {
    }

    /**
     * Describes the {@link Deprecated} annotation on a class.
     *
     * @param className fully qualified class name
     * @return "removed" if the class does not exist, otherwise "forRemoval=..., since=..." or "not deprecated"
     */
    public static String classDeprecation(String className) {
        try {
            return describe(Class.forName(className).getAnnotation(Deprecated.class));
        } catch (ClassNotFoundException e) {
            return "removed";
        }
    }

    /**
     * Describes the {@link Deprecated} annotation on a public method.
     *
     * @param type       the declaring class
     * @param methodName a no-argument method name
     * @return "forRemoval=..., since=..." or "not deprecated"
     */
    public static String methodDeprecation(Class<?> type, String methodName) {
        try {
            Method method = type.getMethod(methodName);
            return describe(method.getAnnotation(Deprecated.class));
        } catch (NoSuchMethodException e) {
            return "removed";
        }
    }

    private static String describe(Deprecated deprecated) {
        return deprecated == null ? "not deprecated"
                : "forRemoval=" + deprecated.forRemoval() + ", since=" + deprecated.since();
    }

    /**
     * Checks whether a module ships with the running JDK image.
     *
     * @param moduleName module name
     * @return true if present
     */
    public static boolean systemModulePresent(String moduleName) {
        return ModuleFinder.ofSystem().find(moduleName).isPresent();
    }

    /**
     * Prints a deterministic walkthrough.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Deprecations, removals and incubators in Java 17 ==");
        out.println("JEP 411 System.getSecurityManager()   : " + methodDeprecation(System.class, "getSecurityManager"));
        out.println("JEP 411 java.lang.SecurityManager     : " + classDeprecation("java.lang.SecurityManager"));
        out.println("JEP 398 java.applet.Applet            : " + classDeprecation("java.applet.Applet"));
        out.println("JEP 407 java.rmi.activation.Activatable: " + classDeprecation("java.rmi.activation.Activatable"));
        out.println("JEP 407 java.rmi.Remote (RMI itself)  : " + classDeprecation("java.rmi.Remote"));
        out.println("[INCUBATOR in Java 17, JEP 412] jdk.incubator.foreign present = " + systemModulePresent("jdk.incubator.foreign"));
        out.println("[INCUBATOR in Java 17, JEP 414] jdk.incubator.vector present  = " + systemModulePresent("jdk.incubator.vector"));
        out.println("JEP 410 jdk.aot module present        : " + systemModulePresent("jdk.aot"));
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
