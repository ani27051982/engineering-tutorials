package com.tutorials.java17.encapsulation;

import java.io.PrintStream;
import java.lang.reflect.Field;
import java.lang.reflect.InaccessibleObjectException;

/**
 * Strongly encapsulate JDK internals (JEP 403, Java 17).
 *
 * <p>Java 16 (JEP 396) made strong encapsulation the default but still accepted
 * {@code --illegal-access=permit} to switch it off globally. <b>Java 17 removes that option</b>:
 * {@code --illegal-access} is ignored with a warning, and the only way to reach a non-public member
 * of a JDK class is an explicit, targeted {@code --add-opens module/package=target-module}
 * (or {@code Add-Opens} in an executable JAR's manifest).
 *
 * <p>What still works: every public API; {@code sun.misc.Unsafe} and {@code sun.reflect.ReflectionFactory}
 * in module {@code jdk.unsupported}, which stays open until replacements exist. The
 * {@link Module} API tells you what is open: {@code module.isOpen(packageName)} and
 * {@code module.isExported(packageName)}.
 *
 * @author Animesh Kumar Dubey
 */
public final class EncapsulationExample {

    private EncapsulationExample() {
    }

    /**
     * Asks the module system whether a package of a module is open to code in the unnamed module.
     *
     * @param anyClassInModule a class whose module is inspected
     * @param packageName      the package to check
     * @return true if deep reflection into that package is allowed for us
     */
    public static boolean isOpenToUs(Class<?> anyClassInModule, String packageName) {
        Module ourModule = EncapsulationExample.class.getModule(); // the unnamed module on the class path
        return anyClassInModule.getModule().isOpen(packageName, ourModule);
    }

    /**
     * Tries deep reflection on {@code java.lang.String.value}.
     *
     * @return "accessible" or the exception's simple name
     */
    public static String reflectIntoString() {
        try {
            Field value = String.class.getDeclaredField("value");
            value.setAccessible(true);
            return "accessible";
        } catch (InaccessibleObjectException e) {
            return e.getClass().getSimpleName();
        } catch (NoSuchFieldException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Prints a deterministic walkthrough. Run it in a JVM with
     * {@code --add-opens java.base/java.lang=ALL-UNNAMED} to see the java.lang lines change.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Strongly encapsulate JDK internals (JEP 403, Java 17) ==");
        out.println("java.base exports java.lang          = " + Object.class.getModule().isExported("java.lang"));
        out.println("java.base opens java.lang to us      = " + isOpenToUs(Object.class, "java.lang"));
        out.println("String.value setAccessible(true)     -> " + reflectIntoString());
        out.println("java.base exports sun.nio.ch         = " + Object.class.getModule().isExported("sun.nio.ch"));
        try {
            Class<?> unsafe = Class.forName("sun.misc.Unsafe");
            out.println("jdk.unsupported opens sun.misc to us = " + isOpenToUs(unsafe, "sun.misc"));
        } catch (ClassNotFoundException e) {
            out.println("sun.misc.Unsafe not available");
        }
        out.println("--illegal-access=permit              : ignored since 17 (see JvmFlagsIntegrationTest)");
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
