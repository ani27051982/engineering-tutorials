package com.tutorials.java15.hiddenclasses;

import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.function.Supplier;

/**
 * Hidden classes (JEP 371, STANDARD in Java 15).
 *
 * <p>Frameworks (and the JDK itself, for lambdas) generate classes at run time. Before Java 15
 * they used {@code ClassLoader.defineClass} or the internal {@code Unsafe.defineAnonymousClass}.
 * Both have problems: a class defined through a loader is visible to everyone by name and lives
 * as long as its loader; {@code Unsafe} is not a supported API.
 *
 * <p>{@link MethodHandles.Lookup#defineHiddenClass(byte[], boolean, MethodHandles.Lookup.ClassOption...)}
 * defines a class that:
 * <ul>
 *   <li>cannot be found by name ({@code Class.forName} fails, other classes cannot link to it);
 *       you only reach it through the returned {@code Lookup} / {@code Class} object;</li>
 *   <li>has a name like {@code pkg.Name/0x0000000800c01234} (the part after the slash makes each
 *       definition unique, so the same bytes can be defined many times);</li>
 *   <li>can be unloaded as soon as it is unreachable, unless defined with {@code ClassOption.STRONG};</li>
 *   <li>can join the lookup class's nest ({@code ClassOption.NESTMATE}) to access its private members.</li>
 * </ul>
 * Since JDK 15, lambdas themselves are hidden classes.
 *
 * @author Animesh Kumar Dubey
 */
public final class HiddenClassesExample {

    private HiddenClassesExample() {
    }

    /**
     * Reads the compiled bytes of {@link GreeterTemplate} from the class path.
     *
     * @return the contents of {@code GreeterTemplate.class}
     */
    public static byte[] templateBytes() {
        // getResourceAsStream with a relative name looks next to this class, i.e. in the same package.
        try (InputStream in = HiddenClassesExample.class.getResourceAsStream("GreeterTemplate.class")) {
            if (in == null) {
                throw new IllegalStateException("GreeterTemplate.class not found on the class path");
            }
            return in.readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Defines a new hidden class from class-file bytes.
     *
     * @param bytes class-file bytes of a class in this package
     * @return the hidden class
     * @throws IllegalAccessException if the lookup lacks full privilege access (never for our own lookup)
     * @throws IllegalArgumentException if the bytes describe a class in another package
     */
    public static Class<?> defineHidden(byte[] bytes) throws IllegalAccessException {
        // Our own lookup has full privileges in this package, which defineHiddenClass requires.
        MethodHandles.Lookup lookup = MethodHandles.lookup();
        // initialize = true runs the static initializer now; no ClassOption -> not a nestmate,
        // weakly reachable (unloadable when no longer used).
        MethodHandles.Lookup hiddenLookup = lookup.defineHiddenClass(bytes, true);
        return hiddenLookup.lookupClass();
    }

    /**
     * Creates an instance of a hidden class built from {@link GreeterTemplate}'s bytes and
     * calls it through the {@link Supplier} interface (the only way to "name" it in source code).
     *
     * @return the greeting produced by the hidden class
     */
    @SuppressWarnings("unchecked")
    public static String greetFromHiddenClass() {
        try {
            MethodHandles.Lookup hiddenLookup = MethodHandles.lookup().defineHiddenClass(templateBytes(), true);
            // Use the hidden class's OWN lookup to find its package-private constructor.
            MethodHandle constructor = hiddenLookup.findConstructor(hiddenLookup.lookupClass(),
                    MethodType.methodType(void.class));
            Supplier<String> greeter = (Supplier<String>) constructor.invoke();
            return greeter.get();
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
    }

    /**
     * Tries to find a class by name, the way ordinary code links to classes.
     *
     * @param name binary class name
     * @return true if {@code Class.forName} finds it
     */
    public static boolean findableByName(String name) {
        try {
            Class.forName(name);
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    /**
     * Prints a deterministic walkthrough (the unique suffix of hidden class names is not printed).
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Hidden classes (JEP 371, standard in Java 15) ==");
        try {
            byte[] bytes = templateBytes();
            Class<?> first = defineHidden(bytes);
            Class<?> second = defineHidden(bytes);
            out.println("GreeterTemplate.class.isHidden() = " + GreeterTemplate.class.isHidden());
            out.println("hidden.isHidden()                = " + first.isHidden());
            out.println("hidden name starts with template name + '/': "
                    + first.getName().startsWith(GreeterTemplate.class.getName() + "/"));
            out.println("same bytes defined twice -> distinct classes: " + (first != second));
            out.println("Class.forName(hidden name) finds it: " + findableByName(first.getName()));
            out.println("Class.forName(template name) finds it: " + findableByName(GreeterTemplate.class.getName()));
            out.println("hidden class says: " + greetFromHiddenClass());
            Runnable lambda = () -> { };
            out.println("a lambda's class is hidden too: " + lambda.getClass().isHidden());
        } catch (IllegalAccessException e) {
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
