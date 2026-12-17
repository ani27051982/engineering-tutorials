package com.tutorials.java24.unsafewarnings;

import com.tutorials.java24.support.JavaLauncher;
import java.io.PrintStream;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.reflect.Field;

/**
 * Warn upon use of memory-access methods in {@code sun.misc.Unsafe} (JEP 498, Java 24): the first
 * call to an off-heap or on-heap memory-access method of {@code sun.misc.Unsafe}
 * ({@code allocateMemory}, {@code putLong}, {@code getInt}, ...) prints a warning on stderr. The
 * switch {@code --sun-misc-unsafe-memory-access=allow|warn|debug|deny} controls it; {@code warn} is
 * the default in 24 and {@code deny} makes the methods throw {@link UnsupportedOperationException}.
 *
 * <p>Why: these methods were deprecated for removal in Java 23 (JEP 471). Their supported
 * replacements are {@code VarHandle} (Java 9) and the Foreign Function &amp; Memory API (Java 22,
 * {@link MemorySegment}), which are bounds-checked and just as fast. The warning tells you which
 * library still needs updating before the methods start throwing by default.
 *
 * <p>This class shows the replacement in the demo (in-process, deterministic) and keeps the old
 * Unsafe code in {@link LegacyUnsafeUser}, which the integration test runs in child JVMs to
 * capture the warning and the {@code deny} behaviour.
 *
 * @author Animesh Kumar Dubey
 */
public final class UnsafeMemoryAccessExample {

    /** Option that selects the Unsafe memory-access mode. */
    public static final String MODE_OPTION = "--sun-misc-unsafe-memory-access=";

    private UnsafeMemoryAccessExample() {
    }

    /**
     * The supported replacement: allocate 8 bytes off-heap with the FFM API, write and read a
     * long. The arena frees the memory when closed, so there is no leak and no use-after-free.
     *
     * @param value the value to store
     * @return the value read back
     */
    public static long roundTripWithMemorySegment(long value) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment segment = arena.allocate(ValueLayout.JAVA_LONG);
            segment.set(ValueLayout.JAVA_LONG, 0, value);
            return segment.get(ValueLayout.JAVA_LONG, 0);
        }
    }

    /**
     * What Unsafe never did: an out-of-bounds access on a segment is an exception, not memory
     * corruption.
     *
     * @return the exception's simple name
     */
    public static String outOfBoundsAccess() {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment segment = arena.allocate(4);
            segment.get(ValueLayout.JAVA_LONG, 0); // needs 8 bytes, only 4 exist
            return "no exception";
        } catch (IndexOutOfBoundsException e) {
            return e.getClass().getSimpleName();
        }
    }

    /** The legacy code path, run only in a child JVM (see the class comment). */
    public static final class LegacyUnsafeUser {

        private LegacyUnsafeUser() {
        }

        /**
         * Allocates, writes, reads and frees 8 bytes with {@code sun.misc.Unsafe}.
         *
         * @param args ignored
         * @throws ReflectiveOperationException if Unsafe cannot be obtained
         */
        @SuppressWarnings({"removal", "deprecation"}) // terminally deprecated; that is the lesson
        public static void main(String[] args) throws ReflectiveOperationException {
            Field field = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
            field.setAccessible(true); // jdk.unsupported opens sun.misc, so this works
            sun.misc.Unsafe unsafe = (sun.misc.Unsafe) field.get(null);
            try {
                long address = unsafe.allocateMemory(8);
                unsafe.putLong(address, 42L);
                System.out.println("read back " + unsafe.getLong(address));
                unsafe.freeMemory(address);
            } catch (UnsupportedOperationException e) {
                // deny mode: the call is refused. Only the exception type is printed; the
                // message text is an implementation detail that may differ between JDK builds.
                System.out.println("UnsupportedOperationException");
            }
        }
    }

    /**
     * Runs {@link LegacyUnsafeUser} in a child JVM.
     *
     * @param mode null for the default, or allow/warn/debug/deny
     * @return the child's result
     */
    public static JavaLauncher.Result runLegacy(String mode) {
        java.util.List<String> args = new java.util.ArrayList<>();
        if (mode != null) {
            args.add(MODE_OPTION + mode);
        }
        args.addAll(java.util.List.of("-cp", JavaLauncher.currentClassPath(), LegacyUnsafeUser.class.getName()));
        return JavaLauncher.run(java.nio.file.Path.of("").toAbsolutePath(), args);
    }

    /**
     * Prints the walkthrough.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== sun.misc.Unsafe memory access warns (JEP 498, Java 24) ==");
        out.println("replacement: MemorySegment write/read 42 -> " + roundTripWithMemorySegment(42));
        out.println("MemorySegment out-of-bounds read -> " + outOfBoundsAccess());
        JavaLauncher.Result warn = runLegacy(null);
        out.println("legacy Unsafe, default mode: stdout '" + warn.stdout().strip() + "', warning printed: "
                + warn.stderr().contains("WARNING: A terminally deprecated method in sun.misc.Unsafe has been called"));
        JavaLauncher.Result deny = runLegacy("deny");
        out.println("legacy Unsafe, " + MODE_OPTION + "deny: " + deny.stdout().strip());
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
