package com.tutorials.java21.ffm;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.io.PrintStream;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.VarHandle;

/**
 * Foreign Function &amp; Memory API (JEP 442, <strong>third PREVIEW in Java 21</strong>; final in
 * Java 22 as JEP 454): work with memory outside the Java heap and call native C functions without
 * JNI.
 *
 * <p>JNI needs C glue code compiled per platform, and {@code ByteBuffer.allocateDirect} is limited
 * to 2 GB with no deterministic free. The FFM API offers:
 * <ul>
 *   <li>{@link Arena}: owns native memory; closing the arena frees everything it allocated, and any
 *       later access fails safely instead of crashing the JVM;</li>
 *   <li>{@link MemorySegment}: a bounds-checked view of a memory region;</li>
 *   <li>{@link MemoryLayout} / {@code ValueLayout}: describe C types and structs, giving
 *       {@link VarHandle}s to read and write fields by name;</li>
 *   <li>{@link Linker}: turns a native function address plus a {@link FunctionDescriptor} into a
 *       {@link MethodHandle} ("downcall").</li>
 * </ul>
 * Java 21 method names differ from the final API (e.g. {@code allocateUtf8String} became
 * {@code allocateFrom} in 22), which is exactly why previews need the matching JDK.
 *
 * @author Animesh Kumar Dubey
 */
public final class ForeignMemoryExample {

    /** Marker printed by the demo. */
    public static final String STATUS = "[PREVIEW in Java 21 (third preview), JEP 442; final in Java 22]";

    /** C struct {@code struct point { int x; int y; }} described as a layout. */
    public static final MemoryLayout POINT = MemoryLayout.structLayout(
            JAVA_INT.withName("x"),
            JAVA_INT.withName("y"));

    /** Accessor for field {@code x}; in Java 21 its coordinate is just the segment. */
    private static final VarHandle POINT_X = POINT.varHandle(MemoryLayout.PathElement.groupElement("x"));

    /** Accessor for field {@code y}. */
    private static final VarHandle POINT_Y = POINT.varHandle(MemoryLayout.PathElement.groupElement("y"));

    private ForeignMemoryExample() {
    }

    /**
     * Calls the C library's {@code size_t strlen(const char*)} through a downcall handle.
     *
     * @param text a Java string (converted to a NUL-terminated UTF-8 C string)
     * @return the byte length computed by C
     */
    public static long strlen(String text) {
        Linker linker = Linker.nativeLinker();
        MemorySegment strlenAddress = linker.defaultLookup().find("strlen").orElseThrow();
        // size_t strlen(const char*) -> returns long, takes an address
        MethodHandle strlen = linker.downcallHandle(strlenAddress, FunctionDescriptor.of(JAVA_LONG, ADDRESS));
        try (Arena arena = Arena.ofConfined()) {          // freed at the end of the block
            MemorySegment cString = arena.allocateUtf8String(text); // Java 21 name of the method
            return (long) strlen.invokeExact(cString);
        } catch (Throwable t) {
            throw new IllegalStateException("downcall failed", t);
        }
    }

    /**
     * Allocates an off-heap int array, fills it and sums it.
     *
     * @param values values to copy off-heap
     * @return their sum, read back from native memory
     */
    public static long sumOffHeap(int... values) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment array = arena.allocateArray(JAVA_INT, values); // copies the Java array
            long sum = 0;
            for (long i = 0; i < values.length; i++) {
                sum += array.getAtIndex(JAVA_INT, i);
            }
            return sum;
        }
    }

    /**
     * Writes and reads a C struct through layout var handles.
     *
     * @param x x value
     * @param y y value
     * @return "point(x, y) in 8 bytes"
     */
    public static String structRoundTrip(int x, int y) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment point = arena.allocate(POINT);
            POINT_X.set(point, x);
            POINT_Y.set(point, y);
            return "point(" + (int) POINT_X.get(point) + ", " + (int) POINT_Y.get(point) + ") in "
                    + point.byteSize() + " bytes";
        }
    }

    /**
     * Shows the safety net: a segment cannot be used after its arena is closed.
     *
     * @return the exception type raised by the late access
     */
    public static String useAfterClose() {
        MemorySegment leaked;
        try (Arena arena = Arena.ofConfined()) {
            leaked = arena.allocate(JAVA_INT);
        }
        try {
            leaked.get(JAVA_INT, 0);
            return "no error";
        } catch (IllegalStateException e) {
            return "IllegalStateException (memory already freed)";
        }
    }

    /**
     * Bounds checks: reading past the end throws instead of reading random memory.
     *
     * @return the exception type raised
     */
    public static String outOfBounds() {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment four = arena.allocate(4);
            four.get(JAVA_LONG, 0); // 8 bytes from a 4-byte segment
            return "no error";
        } catch (IndexOutOfBoundsException e) {
            return "IndexOutOfBoundsException";
        }
    }

    /**
     * Prints the walkthrough.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Foreign Function & Memory API " + STATUS + " ==");
        out.println("strlen(\"Hello, FFM\") via C = " + strlen("Hello, FFM"));
        out.println("sumOffHeap(1..5) = " + sumOffHeap(1, 2, 3, 4, 5));
        out.println("struct: " + structRoundTrip(3, 4));
        out.println("use after close -> " + useAfterClose());
        out.println("read 8 bytes from 4 -> " + outOfBounds());
    }

    /**
     * Runs the demo on the console.
     *
     * @param args unused
     */
    public static void main(String[] args) {
        demo(System.out);
    }
}
