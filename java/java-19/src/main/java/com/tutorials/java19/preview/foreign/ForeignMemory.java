package com.tutorials.java19.preview.foreign;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.io.PrintStream;
import java.lang.foreign.Addressable;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.GroupLayout;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemoryLayout.PathElement;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.MemorySession;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.VarHandle;
import java.util.Arrays;

/**
 * JEP 424 (PREVIEW in Java 19, first preview): the Foreign Function &amp; Memory API in
 * {@code java.lang.foreign}.
 *
 * <p>Calling C from Java used to mean JNI: C glue code, a native build per platform and crashes
 * that take the JVM down. Off-heap memory meant {@code ByteBuffer} (2 GB limit, no deterministic
 * free) or the unsupported {@code sun.misc.Unsafe}. After two incubators (Java 17, 18) the API
 * moved into {@code java.base} as a preview:
 * <ul>
 *   <li>{@link MemorySegment}: a bounded, typed view of native or heap memory; every access is
 *       checked (bounds, liveness, owning thread);</li>
 *   <li>{@link MemorySession}: controls the lifetime of segments; {@code openConfined()} gives
 *       a session that one thread owns and that frees its memory on {@code close()} (it is a
 *       {@code SegmentAllocator} too);</li>
 *   <li>{@link MemoryLayout} / {@code ValueLayout}: describe C types and structs, and give
 *       {@link VarHandle}s for named fields;</li>
 *   <li>{@link Linker}: turns a C function into a {@link MethodHandle} (a "downcall"); no C
 *       code is written at all.</li>
 * </ul>
 * In Java 19 an address is an {@code Addressable} / {@code MemoryAddress}; Java 20 replaced
 * MemorySession with Arena/SegmentScope and dropped MemoryAddress (see {@code java/java-20}).
 * Linker methods are "restricted": run with {@code --enable-native-access=ALL-UNNAMED} to avoid
 * a warning. Preview: needs {@code --enable-preview} on JDK 19.
 *
 * @author Animesh Kumar Dubey
 */
public final class ForeignMemory {

    /** C {@code struct point { int x; int y; }} as a layout with named fields. */
    public static final GroupLayout POINT = MemoryLayout.structLayout(
            JAVA_INT.withName("x"), JAVA_INT.withName("y"));

    /** VarHandles for the two fields; their only coordinate is the segment holding the struct. */
    private static final VarHandle POINT_X = POINT.varHandle(PathElement.groupElement("x"));
    private static final VarHandle POINT_Y = POINT.varHandle(PathElement.groupElement("y"));

    private ForeignMemory() {
    }

    /**
     * Calls the C library's {@code size_t strlen(const char *s)} on a Java string: the string
     * is copied into native memory as a NUL-terminated UTF-8 C string first.
     */
    public static long strlen(String text) throws Throwable {
        Linker linker = Linker.nativeLinker();
        // Find the symbol in the libraries the linker knows (the C standard library).
        MethodHandle strlen = linker.downcallHandle(
                linker.defaultLookup().lookup("strlen").orElseThrow(),
                FunctionDescriptor.of(JAVA_LONG, ADDRESS));
        try (MemorySession session = MemorySession.openConfined()) {
            MemorySegment cString = session.allocateUtf8String(text);
            // The handle's type is (Addressable)long, so invokeExact needs exactly that.
            return (long) strlen.invokeExact((Addressable) cString);
        } // close(): the native memory is freed here, deterministically
    }

    /** Writes values into a native int array and reads them back. */
    public static int[] squaresOffHeap(int count) {
        try (MemorySession session = MemorySession.openConfined()) {
            MemorySegment ints = session.allocateArray(JAVA_INT, count);
            for (int i = 0; i < count; i++) {
                ints.setAtIndex(JAVA_INT, i, i * i);
            }
            return ints.toArray(JAVA_INT);
        }
    }

    /** Fills a native {@code struct point} through its field VarHandles and returns "x,y". */
    public static String pointStruct(int x, int y) {
        try (MemorySession session = MemorySession.openConfined()) {
            MemorySegment point = MemorySegment.allocateNative(POINT, session);
            POINT_X.set(point, x);
            POINT_Y.set(point, y);
            return (int) POINT_X.get(point) + "," + (int) POINT_Y.get(point)
                    + " (struct size " + POINT.byteSize() + " bytes)";
        }
    }

    /** Reading outside the segment is caught (IndexOutOfBoundsException), never a crash. */
    public static String outOfBounds() {
        try (MemorySession session = MemorySession.openConfined()) {
            MemorySegment four = session.allocate(4);
            four.get(JAVA_INT, 4);
            return "read past the end?!";
        } catch (IndexOutOfBoundsException e) {
            return "IndexOutOfBoundsException";
        }
    }

    /** Using a segment after its session closed is caught (IllegalStateException), never a use-after-free. */
    public static String useAfterClose() {
        MemorySegment segment;
        try (MemorySession session = MemorySession.openConfined()) {
            segment = session.allocate(JAVA_INT);
        }
        try {
            segment.get(JAVA_INT, 0);
            return "read freed memory?!";
        } catch (IllegalStateException e) {
            return "IllegalStateException";
        }
    }

    /** A confined session's memory may only be touched by its owner thread (WrongThreadException, new in 19). */
    public static String accessFromOtherThread() throws InterruptedException {
        String[] result = new String[1];
        try (MemorySession session = MemorySession.openConfined()) {
            MemorySegment segment = session.allocate(JAVA_INT);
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

    /** A heap segment wraps a Java array: same API, no native memory. */
    public static String heapSegment() {
        int[] array = {1, 2, 3};
        MemorySegment heap = MemorySegment.ofArray(array);
        heap.setAtIndex(JAVA_INT, 1, 20);
        return Arrays.toString(array) + " native=" + heap.isNative();
    }

    /** Prints the walkthrough. */
    public static void demo(PrintStream out) {
        out.println("[PREVIEW in Java 19, JEP 424] Foreign Function & Memory API (java.lang.foreign)");
        try {
            out.println("strlen(\"Hello, Panama\") via downcall = " + strlen("Hello, Panama"));
            out.println("strlen(\"\") = " + strlen(""));
            out.println("squares in native memory = " + Arrays.toString(squaresOffHeap(6)));
            out.println("struct point = " + pointStruct(3, 4));
            out.println("read past the end -> " + outOfBounds());
            out.println("use after close -> " + useAfterClose());
            out.println("other thread -> " + accessFromOtherThread());
            out.println("heap segment over int[] -> " + heapSegment());
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
    }

    /** Runs the demo on the console (needs --enable-preview on JDK 19). */
    public static void main(String[] args) {
        demo(System.out);
    }
}
