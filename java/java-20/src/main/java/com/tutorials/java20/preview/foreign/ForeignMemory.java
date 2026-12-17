package com.tutorials.java20.preview.foreign;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.io.PrintStream;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.GroupLayout;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemoryLayout.PathElement;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SegmentScope;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.invoke.VarHandle;
import java.util.Arrays;

/**
 * JEP 434 (PREVIEW in Java 20, second preview): the Foreign Function &amp; Memory API.
 *
 * <p>{@code java.lang.foreign} lets Java code allocate and access native memory safely and call
 * C functions without JNI. What changed from Java 19 (JEP 424):
 * <ul>
 *   <li><b>{@code MemorySession} split into {@link Arena} and {@link SegmentScope}</b>: an
 *       arena ({@code Arena.openConfined()} / {@code openShared()}) allocates segments and
 *       frees them all on {@code close()}; a scope ({@code arena.scope()},
 *       {@code SegmentScope.auto()} for GC-managed memory, {@code SegmentScope.global()} for
 *       memory that is never freed) says how long a segment lives;</li>
 *   <li><b>{@code MemoryAddress} and {@code Addressable} are gone</b>: a native address is a
 *       zero-length {@link MemorySegment}; a C pointer argument is passed as a segment;</li>
 *   <li>{@code SymbolLookup.lookup} was renamed {@code find};</li>
 *   <li>the sealed {@link MemoryLayout} hierarchy works with pattern matching.</li>
 * </ul>
 * Linker methods are restricted: run with {@code --enable-native-access=ALL-UNNAMED} to avoid
 * the warning. Preview: needs {@code --enable-preview} on JDK 20. Final in Java 22.
 *
 * @author Animesh Kumar Dubey
 */
public final class ForeignMemory {

    /** C {@code struct point { int x; int y; }}. */
    public static final GroupLayout POINT = MemoryLayout.structLayout(
            JAVA_INT.withName("x"), JAVA_INT.withName("y"));

    /** Field accessors; their only coordinate is the segment that holds the struct. */
    private static final VarHandle POINT_X = POINT.varHandle(PathElement.groupElement("x"));
    private static final VarHandle POINT_Y = POINT.varHandle(PathElement.groupElement("y"));

    private ForeignMemory() {
    }

    /** {@code size_t strlen(const char *)} from the C library, called through a downcall handle. */
    public static long strlen(String text) throws Throwable {
        Linker linker = Linker.nativeLinker();
        MethodHandle strlen = linker.downcallHandle(
                linker.defaultLookup().find("strlen").orElseThrow(), // find(): renamed in Java 20
                FunctionDescriptor.of(JAVA_LONG, ADDRESS));
        try (Arena arena = Arena.openConfined()) {
            MemorySegment cString = arena.allocateUtf8String(text);
            // C pointers are MemorySegments now (no more Addressable / MemoryAddress).
            return (long) strlen.invokeExact(cString);
        } // close(): everything the arena allocated is freed here
    }

    /**
     * qsort comparator called back from C (an "upcall"). The two arguments are pointers to
     * ints; ADDRESS.asUnbounded() in the descriptor makes them readable segments.
     */
    static int compareInts(MemorySegment left, MemorySegment right) {
        return Integer.compare(left.get(JAVA_INT, 0), right.get(JAVA_INT, 0));
    }

    /**
     * Sorts an int array with the C library's {@code qsort}, passing a Java method as the
     * comparator function pointer: a downcall that makes upcalls.
     */
    public static int[] qsort(int[] values) throws Throwable {
        Linker linker = Linker.nativeLinker();
        MethodHandle qsort = linker.downcallHandle(
                linker.defaultLookup().find("qsort").orElseThrow(),
                FunctionDescriptor.ofVoid(ADDRESS, JAVA_LONG, JAVA_LONG, ADDRESS));
        MethodHandle compare = MethodHandles.lookup().findStatic(ForeignMemory.class, "compareInts",
                MethodType.methodType(int.class, MemorySegment.class, MemorySegment.class));
        try (Arena arena = Arena.openConfined()) {
            // The upcall stub is a C function pointer that calls compareInts; it lives as long
            // as the arena.
            MemorySegment comparator = linker.upcallStub(compare,
                    FunctionDescriptor.of(JAVA_INT, ADDRESS.asUnbounded(), ADDRESS.asUnbounded()),
                    arena.scope());
            MemorySegment array = arena.allocateArray(JAVA_INT, values);
            qsort.invokeExact(array, (long) values.length, JAVA_INT.byteSize(), comparator);
            return array.toArray(JAVA_INT);
        }
    }

    /** A native struct written and read through its field VarHandles. */
    public static String pointStruct(int x, int y) {
        try (Arena arena = Arena.openConfined()) {
            MemorySegment point = MemorySegment.allocateNative(POINT, arena.scope());
            POINT_X.set(point, x);
            POINT_Y.set(point, y);
            return (int) POINT_X.get(point) + "," + (int) POINT_Y.get(point)
                    + " (struct size " + POINT.byteSize() + " bytes)";
        }
    }

    /** UTF-8 C string round trip: Java String -&gt; native bytes -&gt; Java String. */
    public static String utf8RoundTrip(String text) {
        try (Arena arena = Arena.openConfined()) {
            MemorySegment cString = arena.allocateUtf8String(text);
            return cString.getUtf8String(0) + " (" + cString.byteSize() + " bytes incl. NUL)";
        }
    }

    /** A segment from a closed arena cannot be used: IllegalStateException. */
    public static String useAfterClose() {
        MemorySegment segment;
        try (Arena arena = Arena.openConfined()) {
            segment = arena.allocate(JAVA_INT);
        }
        try {
            segment.get(JAVA_INT, 0);
            return "read freed memory?!";
        } catch (IllegalStateException e) {
            return "IllegalStateException (scope alive = " + segment.scope().isAlive() + ")";
        }
    }

    /** Out-of-bounds access is an IndexOutOfBoundsException, never a crash. */
    public static String outOfBounds() {
        try (Arena arena = Arena.openConfined()) {
            MemorySegment eightBytes = arena.allocate(8);
            eightBytes.get(JAVA_INT, 8);
            return "read past the end?!";
        } catch (IndexOutOfBoundsException e) {
            return "IndexOutOfBoundsException";
        }
    }

    /** A confined arena's memory is only accessible from its owner thread. */
    public static String accessFromOtherThread() throws InterruptedException {
        String[] result = new String[1];
        try (Arena arena = Arena.openConfined()) {
            MemorySegment segment = arena.allocate(JAVA_INT);
            Thread other = new Thread(() -> {
                try {
                    segment.set(JAVA_INT, 0, 1);
                    result[0] = "allowed?!";
                } catch (WrongThreadException e) {
                    result[0] = "WrongThreadException";
                }
            });
            other.start();
            other.join();
        }
        return result[0];
    }

    /** Automatic and global scopes: no arena to close, the GC (or nobody) frees the memory. */
    public static String otherScopes() {
        MemorySegment auto = MemorySegment.allocateNative(16, SegmentScope.auto());
        auto.set(JAVA_INT, 0, 7);
        MemorySegment global = MemorySegment.allocateNative(4, SegmentScope.global());
        global.set(JAVA_INT, 0, 9);
        return "auto=" + auto.get(JAVA_INT, 0) + " alive=" + auto.scope().isAlive()
                + ", global=" + global.get(JAVA_INT, 0) + " alive=" + global.scope().isAlive();
    }

    /** Prints the walkthrough. */
    public static void demo(PrintStream out) {
        out.println("[PREVIEW in Java 20, JEP 434 (2nd preview)] Foreign Function & Memory API (Arena, SegmentScope)");
        try {
            out.println("strlen(\"Hello, Panama\") = " + strlen("Hello, Panama"));
            out.println("qsort([5, 3, 9, 1, 7]) with a Java comparator = "
                    + Arrays.toString(qsort(new int[] {5, 3, 9, 1, 7})));
            out.println("struct point = " + pointStruct(3, 4));
            out.println("utf8 round trip = " + utf8RoundTrip("caf\u00e9"));
            out.println("use after close -> " + useAfterClose());
            out.println("read past the end -> " + outOfBounds());
            out.println("other thread -> " + accessFromOtherThread());
            out.println("other scopes: " + otherScopes());
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
    }

    /** Runs the demo on the console (needs --enable-preview on JDK 20). */
    public static void main(String[] args) {
        demo(System.out);
    }
}
