package com.tutorials.java24.nativeaccess;

import com.tutorials.java24.support.JavaLauncher;
import java.io.PrintStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Prepare to restrict the use of JNI (JEP 472, Java 24): loading a native library
 * ({@code System.loadLibrary}, {@code System.load}) and other "restricted methods" now print a
 * warning unless native access was enabled for the calling module with
 * {@code --enable-native-access=ALL-UNNAMED} (or a module name). The mode switch
 * {@code --illegal-native-access=allow|warn|deny} decides; {@code warn} is the default in 24 and
 * {@code deny} throws {@link IllegalCallerException}.
 *
 * <p>Why: native code can break every guarantee of the JVM (memory safety, encapsulation). The
 * FFM API (Java 22) already required opting in; JNI now follows, so "integrity by default" covers
 * both. Applications that use native libraries should add the flag now, before deny becomes the
 * default.
 *
 * <p>{@link Module#isNativeAccessEnabled()} reports the state for a module. With
 * {@code --enable-native-access} it is true from the start. In the default warn mode it is false
 * until the module's first restricted call, which prints the warning once and then enables native
 * access for that module (so the warning is not repeated). Under deny it stays false.
 *
 * @author Animesh Kumar Dubey
 */
public final class NativeAccessExample {

    private NativeAccessExample() {
    }

    /** Child-JVM entry point: tries to load a library that does not exist and reports what happened. */
    public static final class LibraryLoader {

        private LibraryLoader() {
        }

        /**
         * Prints the native-access state and the outcome of {@code System.loadLibrary}.
         *
         * @param args ignored
         */
        public static void main(String[] args) {
            System.out.println("nativeAccessEnabled=" + LibraryLoader.class.getModule().isNativeAccessEnabled());
            try {
                System.loadLibrary("tutorial_library_that_does_not_exist");
            } catch (IllegalCallerException e) {
                // deny mode: refused before even looking for the file
                System.out.println("IllegalCallerException");
            } catch (UnsatisfiedLinkError e) {
                // allowed (with or without a warning), then the library is simply not found
                System.out.println("UnsatisfiedLinkError");
            }
        }
    }

    /**
     * Runs {@link LibraryLoader} in a child JVM with extra options.
     *
     * @param options e.g. {@code ["--illegal-native-access=deny"]}
     * @return the child's result
     */
    public static JavaLauncher.Result runLoader(List<String> options) {
        List<String> args = new ArrayList<>(options);
        args.addAll(List.of("-cp", JavaLauncher.currentClassPath(), LibraryLoader.class.getName()));
        return JavaLauncher.run(Path.of("").toAbsolutePath(), args);
    }

    /**
     * Whether the child's stderr carries the JEP 472 warning.
     *
     * @param result a child result
     * @return true if "A restricted method in java.lang.System has been called" was printed
     */
    public static boolean warned(JavaLauncher.Result result) {
        return result.stderr().contains("WARNING: A restricted method in java.lang.System has been called");
    }

    /**
     * Prints the walkthrough: three child JVMs, one per mode.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Restricted JNI: loadLibrary warns unless native access is enabled (JEP 472, Java 24) ==");
        for (List<String> options : List.of(
                List.<String>of(),
                List.of("--enable-native-access=ALL-UNNAMED"),
                List.of("--illegal-native-access=deny"))) {
            JavaLauncher.Result result = runLoader(options);
            out.println((options.isEmpty() ? "(default warn mode)" : options.get(0)) + ": "
                    + String.join(", ", result.stdout().strip().lines().toList()) + ", warning=" + warned(result));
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
