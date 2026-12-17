package com.tutorials.java22.ffm;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.io.PrintStream;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.StructLayout;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.invoke.VarHandle;
import java.util.Arrays;

/**
 * Foreign Function &amp; Memory API (JEP 454, <strong>standard in Java 22</strong>, after three
 * previews): access native memory and call native libraries from pure Java, replacing JNI and
 * {@code sun.misc.Unsafe} for most uses.
 *
 * <p>The pieces, all in {@code java.lang.foreign}:
 * <ul>
 *   <li>{@link Arena} controls lifetime: {@code ofConfined()} (one thread, freed on close),
 *       {@code ofShared()} (many threads), {@code ofAuto()} (freed by the GC), {@code global()} (never freed);</li>
 *   <li>{@link MemorySegment} is a bounds-checked, lifetime-checked region of memory (native or a
 *       Java array via {@code MemorySegment.ofArray});</li>
 *   <li>{@link MemoryLayout} and {@code ValueLayout} describe C data; a struct layout yields
 *       {@link VarHandle}s to read/write fields by name;</li>
 *   <li>{@link Linker} creates <em>downcall</em> handles (Java calls C) and <em>upcall</em> stubs
 *       (C calls back into Java, e.g. a comparator for {@code qsort}).</li>
 * </ul>
 * Calling native code is <em>restricted</em>: without {@code --enable-native-access=ALL-UNNAMED}
 * the JVM prints a warning (a future release will refuse).
 *
 * @author Animesh Kumar Dubey
 */
// javac's "restricted" lint flags every call to a restricted method (downcallHandle, upcallStub,
// withTargetLayout). Calling them is the whole point of this lesson, so the warning is silenced
// here and the run-time side is handled by --enable-native-access in pom.xml.
@SuppressWarnings("restricted")
public final class ForeignFunctionMemoryExample {

    /** {@code struct point { int x; int y; }}. */
    public static final StructLayout POINT = MemoryLayout.structLayout(
            JAVA_INT.withName("x"),
            JAVA_INT.withName("y"));

    /**
     * Field accessors. Since Java 22, layout var handles take an extra {@code long} base offset
     * coordinate: {@code X.get(segment, 0L)} (in the Java 21 preview it was {@code X.get(segment)}).
     */
    private static final VarHandle X = POINT.varHandle(MemoryLayout.PathElement.groupElement("x"));

    /** Accessor for field {@code y}; see {@link #X}. */
    private static final VarHandle Y = POINT.varHandle(MemoryLayout.PathElement.groupElement("y"));

    private static final Linker LINKER = Linker.nativeLinker();

    private ForeignFunctionMemoryExample() {
    }

    /**
     * Calls C {@code size_t strlen(const char *s)}.
     *
     * @param text Java text, converted to a NUL-terminated UTF-8 string off-heap
     * @return the number of bytes before the NUL
     */
    public static long strlen(String text) {
        MethodHandle strlen = LINKER.downcallHandle(
                LINKER.defaultLookup().find("strlen").orElseThrow(),
                FunctionDescriptor.of(JAVA_LONG, ADDRESS));
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment cString = arena.allocateFrom(text); // final API name (21 preview: allocateUtf8String)
            return (long) strlen.invokeExact(cString);
        } catch (Throwable t) {
            throw new IllegalStateException("strlen downcall failed", t);
        }
    }

    /**
     * The Java side of the {@code qsort} comparator: C passes two pointers to ints.
     *
     * @param a pointer to the first int (a zero-length segment re-sized by the target layout)
     * @param b pointer to the second int
     * @return negative, zero or positive like {@link Integer#compare}
     */
    public static int compareInts(MemorySegment a, MemorySegment b) {
        return Integer.compare(a.get(JAVA_INT, 0), b.get(JAVA_INT, 0));
    }

    /**
     * Sorts an array with C's {@code qsort}, passing {@link #compareInts} as a function pointer
     * (an <em>upcall</em>): C calls back into Java for every comparison.
     *
     * @param values values to sort (not modified)
     * @return a sorted copy
     */
    public static int[] qsort(int[] values) {
        // void qsort(void *base, size_t nmemb, size_t size, int (*compar)(const void *, const void *))
        MethodHandle qsort = LINKER.downcallHandle(
                LINKER.defaultLookup().find("qsort").orElseThrow(),
                FunctionDescriptor.ofVoid(ADDRESS, JAVA_LONG, JAVA_LONG, ADDRESS));
        // The comparator's C signature; withTargetLayout lets Java read the int behind each pointer.
        FunctionDescriptor comparatorDescriptor = FunctionDescriptor.of(JAVA_INT,
                ADDRESS.withTargetLayout(JAVA_INT), ADDRESS.withTargetLayout(JAVA_INT));
        try (Arena arena = Arena.ofConfined()) {
            MethodHandle compare = MethodHandles.lookup().findStatic(ForeignFunctionMemoryExample.class,
                    "compareInts", MethodType.methodType(int.class, MemorySegment.class, MemorySegment.class));
            // The stub is a C function pointer that is valid as long as the arena is open.
            MemorySegment comparator = LINKER.upcallStub(compare, comparatorDescriptor, arena);
            MemorySegment array = arena.allocateFrom(JAVA_INT, values); // copy to native memory
            qsort.invokeExact(array, (long) values.length, JAVA_INT.byteSize(), comparator);
            return array.toArray(JAVA_INT);                             // copy back to the heap
        } catch (Throwable t) {
            throw new IllegalStateException("qsort failed", t);
        }
    }

    /**
     * Writes and reads a struct through layout var handles.
     *
     * @param x x
     * @param y y
     * @return "(x, y), 8 bytes"
     */
    public static String pointRoundTrip(int x, int y) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment point = arena.allocate(POINT);
            X.set(point, 0L, x); // base offset 0: the struct starts at the beginning of the segment
            Y.set(point, 0L, y);
            return "(" + (int) X.get(point, 0L) + ", " + (int) Y.get(point, 0L) + "), " + point.byteSize() + " bytes";
        }
    }

    /**
     * Allocates an array of structs and fills it using a sequence layout and slices.
     *
     * @param count number of points
     * @return the sum of x + y over all points, where point i = (i, 10 * i)
     */
    public static long sumOfPoints(int count) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment points = arena.allocate(MemoryLayout.sequenceLayout(count, POINT));
            long sum = 0;
            for (int i = 0; i < count; i++) {
                long base = i * POINT.byteSize(); // the base offset coordinate selects the element
                X.set(points, base, i);
                Y.set(points, base, 10 * i);
                sum += (int) X.get(points, base) + (int) Y.get(points, base);
            }
            return sum;
        }
    }

    /**
     * A heap segment wraps a Java array, so the same API works on and off heap.
     *
     * @param values a Java array
     * @return the array's byte size as a segment
     */
    public static long heapSegmentSize(int[] values) {
        return MemorySegment.ofArray(values).byteSize();
    }

    /**
     * Prints the walkthrough.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Foreign Function & Memory API (standard in Java 22, JEP 454) ==");
        out.println("strlen(\"Java 22\") via C = " + strlen("Java 22"));
        out.println("qsort([5, 3, 9, 1]) with a Java comparator upcall = " + Arrays.toString(qsort(new int[] {5, 3, 9, 1})));
        out.println("struct point " + pointRoundTrip(7, -2));
        out.println("sumOfPoints(4) = " + sumOfPoints(4));
        out.println("heap segment over int[3] = " + heapSegmentSize(new int[3]) + " bytes");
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
