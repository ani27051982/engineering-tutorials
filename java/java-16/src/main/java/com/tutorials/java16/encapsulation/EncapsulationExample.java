package com.tutorials.java16.encapsulation;

import java.io.PrintStream;
import java.lang.reflect.Field;
import java.lang.reflect.InaccessibleObjectException;

/**
 * Strongly encapsulate JDK internals by default (JEP 396, Java 16).
 *
 * <p>Since Java 9 the JDK is made of modules, and non-exported or non-opened packages are
 * internal. Until Java 15 the launcher still defaulted to {@code --illegal-access=permit}: deep
 * reflection into JDK internals (e.g. {@code setAccessible(true)} on {@code String.value}) worked
 * with a one-time warning. <b>Java 16 changes the default to {@code deny}</b>: such reflection now
 * throws {@link InaccessibleObjectException} unless the package is opened explicitly with
 * {@code --add-opens module/package=ALL-UNNAMED}. ({@code --illegal-access=permit} could still be
 * used in 16; Java 17, JEP 403, removed that escape hatch.)
 *
 * <p>Not affected: public API (also public members found by reflection), and the critical
 * internal APIs in module {@code jdk.unsupported} such as {@code sun.misc.Unsafe}, which stay
 * open until supported replacements exist.
 *
 * @author Animesh Kumar Dubey
 */
public final class EncapsulationExample {

    private EncapsulationExample() {
    }

    /**
     * Tries deep reflection on the private field {@code java.lang.String.value}.
     *
     * @return true only if the package java.lang was opened to us (e.g. with --add-opens)
     */
    public static boolean canOpenStringInternals() {
        try {
            Field value = String.class.getDeclaredField("value"); // FINDING it is allowed...
            return value.trySetAccessible();                     // ...making it accessible is not
        } catch (NoSuchFieldException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Calls {@code setAccessible(true)}, which throws instead of returning false.
     *
     * @return the simple name of the exception thrown, or "accessible" if none
     */
    public static String setAccessibleOnStringInternals() {
        try {
            Field value = String.class.getDeclaredField("value");
            value.setAccessible(true);
            return "accessible";
        } catch (InaccessibleObjectException e) {
            // The message names the module and package and is the best hint for the fix.
            return e.getClass().getSimpleName();
        } catch (NoSuchFieldException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Checks whether the message of the encapsulation error tells you which package to open.
     *
     * @return true if the message mentions {@code opens java.lang}
     */
    public static boolean errorMessageNamesThePackage() {
        try {
            String.class.getDeclaredField("value").setAccessible(true);
            return false;
        } catch (InaccessibleObjectException e) {
            return e.getMessage().contains("does not \"opens java.lang\"");
        } catch (NoSuchFieldException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * {@code sun.misc.Unsafe} lives in jdk.unsupported, which still opens sun.misc.
     *
     * @return true if {@code Unsafe.theUnsafe} can be made accessible
     */
    public static boolean unsafeStillReachable() {
        try {
            Class<?> unsafe = Class.forName("sun.misc.Unsafe");
            return unsafe.getDeclaredField("theUnsafe").trySetAccessible();
        } catch (ReflectiveOperationException e) {
            return false;
        }
    }

    /**
     * Public API via reflection is unaffected.
     *
     * @return the length of "java" obtained through reflection on a public method
     */
    public static int publicReflectionStillWorks() {
        try {
            return (int) String.class.getMethod("length").invoke("java");
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Prints a deterministic walkthrough. Run it with
     * {@code --add-opens java.base/java.lang=ALL-UNNAMED} to see the first two lines change.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Strong encapsulation of JDK internals by default (JEP 396, Java 16) ==");
        out.println("String.value trySetAccessible()  = " + canOpenStringInternals());
        out.println("String.value setAccessible(true) -> " + setAccessibleOnStringInternals());
        out.println("public reflection (length)       = " + publicReflectionStillWorks());
        out.println("sun.misc.Unsafe.theUnsafe usable = " + unsafeStillReachable() + " (jdk.unsupported stays open)");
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
