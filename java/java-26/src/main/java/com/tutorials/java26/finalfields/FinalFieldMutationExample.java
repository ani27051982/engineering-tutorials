package com.tutorials.java26.finalfields;

import com.tutorials.java26.support.JavaLauncher;
import java.io.PrintStream;
import java.lang.reflect.Field;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Prepare to make final mean final (JEP 500, Java 26): mutating a {@code final} instance field
 * through deep reflection ({@code Field.setAccessible(true)} followed by {@code Field.set}) now
 * prints a warning, and a future release will refuse it by default.
 *
 * <p>The problem it solves: {@code final} is supposed to mean "assigned once". But since Java 5,
 * {@code setAccessible(true)} let any code overwrite a final instance field later. So the JVM
 * cannot trust final fields (no constant folding of them), and a reader cannot trust them
 * either. Serialization libraries, dependency injection and mocking frameworks relied on it.
 * Java 26 starts the migration exactly like the earlier {@code Unsafe} and JNI changes did:
 * <ul>
 *   <li>default mode {@code warn}: the mutation still works, but the first one per module prints
 *       "WARNING: Final field ... has been mutated reflectively by ...";</li>
 *   <li>{@code --enable-final-field-mutation=ALL-UNNAMED} (or a module list, or the JAR manifest
 *       attribute {@code Enable-Final-Field-Mutation}) allows it for that code, without a
 *       warning;</li>
 *   <li>{@code --illegal-final-field-mutation=allow|warn|debug|deny}: {@code deny} makes
 *       {@code Field.set} throw {@link IllegalAccessException} (what later releases will do
 *       by default); {@code debug} also prints a stack trace for every mutation;</li>
 *   <li>the JFR event {@code jdk.FinalFieldMutation} records every such mutation.</li>
 * </ul>
 * Fields that could never be mutated stay that way: {@code static final} fields, and the final
 * fields of records and hidden classes, already reject {@code Field.set}.
 *
 * <p>The demo runs {@link Mutator} in child JVMs, because the mode is a command-line switch and
 * the warning is printed only once per module, here the unnamed module of the class path.
 *
 * @author Animesh Kumar Dubey
 */
public final class FinalFieldMutationExample {

    /** Prefix of the warning that JEP 500 prints on the first mutation. */
    public static final String WARNING_PREFIX = "WARNING: Final field";

    private FinalFieldMutationExample() {
    }

    /** A plain class with a final instance field, as a "configuration" object would have. */
    public static final class Settings {
        private final String mode;

        /**
         * Creates the settings.
         *
         * @param mode the initial mode
         */
        public Settings(String mode) {
            this.mode = mode;
        }

        /**
         * The current mode.
         *
         * @return the mode
         */
        public String mode() {
            return mode;
        }
    }

    /** A record: its final fields have never been writable through reflection (since Java 15). */
    public record Point(int x, int y) {
    }

    /**
     * Overwrites {@code settings.mode} through deep reflection, the way old frameworks did.
     *
     * @param settings the object to modify
     * @param newMode the value to write into the final field
     * @return "mutated to X", or the name of the exception if the JVM refused
     */
    public static String mutate(Settings settings, String newMode) {
        try {
            Field field = Settings.class.getDeclaredField("mode");
            field.setAccessible(true);        // suppresses language access checks (private)
            field.set(settings, newMode);     // Java 26: warns here (default mode) or throws (deny)
            return "mutated to " + settings.mode();
        } catch (IllegalAccessException e) {
            return "IllegalAccessException";
        } catch (NoSuchFieldException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Tries the same on a record component's field, which was never allowed.
     *
     * @param point the record
     * @return the exception name, or "mutated" if the JVM allowed it
     */
    public static String mutateRecord(Point point) {
        try {
            Field field = Point.class.getDeclaredField("x");
            field.setAccessible(true);
            field.setInt(point, 99);
            return "mutated";
        } catch (IllegalAccessException e) {
            return "IllegalAccessException";
        } catch (NoSuchFieldException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * The supported alternative: instead of mutating a final field, create a new object (or
     * make the field non-final on purpose). Shown for contrast; nothing reflective happens.
     *
     * @param settings the old settings
     * @param newMode the wanted mode
     * @return a fresh object with the new mode
     */
    public static Settings withMode(Settings settings, String newMode) {
        return new Settings(newMode);
    }

    /** Child-JVM entry point: mutates once, mutates a record, prints both outcomes. */
    public static final class Mutator {

        private Mutator() {
        }

        /**
         * Runs the two mutations.
         *
         * @param args ignored
         */
        public static void main(String[] args) {
            System.out.println(mutate(new Settings("safe"), "unsafe"));
            System.out.println("record: " + mutateRecord(new Point(1, 2)));
        }
    }

    /**
     * Runs {@link Mutator} in a child JVM with extra options.
     *
     * @param options e.g. {@code ["--illegal-final-field-mutation=deny"]}
     * @return the child's result
     */
    public static JavaLauncher.Result runMutator(List<String> options) {
        List<String> args = new ArrayList<>(options);
        args.addAll(List.of("-cp", JavaLauncher.currentClassPath(), Mutator.class.getName()));
        return JavaLauncher.run(Path.of("").toAbsolutePath(), args);
    }

    /**
     * Whether the child printed the JEP 500 warning.
     *
     * @param result a child's result
     * @return true if stderr contains the warning
     */
    public static boolean warned(JavaLauncher.Result result) {
        return result.stderr().contains(WARNING_PREFIX) && result.stderr().contains("has been mutated reflectively");
    }

    /**
     * Prints the walkthrough: one child JVM per mode.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Prepare to make final mean final (JEP 500, Java 26) ==");
        out.println("supported way, a new object: " + withMode(new Settings("safe"), "unsafe").mode());
        for (List<String> options : List.of(
                List.<String>of(),
                List.of("--enable-final-field-mutation=ALL-UNNAMED"),
                List.of("--illegal-final-field-mutation=deny"))) {
            JavaLauncher.Result result = runMutator(options);
            String label = options.isEmpty() ? "(default warn mode)" : options.get(0);
            out.println(label + ": " + String.join(", ", result.stdout().strip().lines().toList())
                    + ", warning=" + warned(result));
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
