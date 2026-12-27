package com.tutorials.java16.smallapis;

import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.ref.WeakReference;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * Smaller API additions in Java 16 (all STANDARD), found by comparing the Java 15 and 16 API.
 *
 * <ul>
 *   <li>{@link Objects#checkIndex(long, long)}, {@code checkFromToIndex(long, long, long)},
 *       {@code checkFromIndexSize(long, long, long)} and {@code IndexOutOfBoundsException(long)}:
 *       bounds checks for long indexes (large files, off-heap memory).</li>
 *   <li>{@link java.lang.ref.Reference#refersTo(Object)}: ask a weak/soft reference whether it
 *       points to an object WITHOUT calling {@code get()} (which would create a strong reference and
 *       could keep the object alive).</li>
 *   <li>Absolute bulk {@code put(int index, ByteBuffer src, int offset, int length)}, and the same
 *       on the other buffer types: copy without moving either buffer's position. (The absolute
 *       bulk {@code get} and {@code put} with an array came earlier, in Java 13.)</li>
 *   <li>{@code Lookup.defineHiddenClassWithClassData} + {@code MethodHandles.classData}: attach a
 *       live object to a hidden class (frameworks pass constants this way instead of static fields).</li>
 * </ul>
 *
 * @author Animesh Kumar Dubey
 */
public final class SmallApisExample {

    private SmallApisExample() {
    }

    /**
     * Validates a long offset into a large resource.
     *
     * @param offset requested offset
     * @param size   size of the resource
     * @return the offset when valid
     * @throws IndexOutOfBoundsException if {@code offset} is negative or not below {@code size}
     */
    public static long checkedOffset(long offset, long size) {
        // Before 16 only int versions existed; casting a long to int could silently wrap around.
        return Objects.checkIndex(offset, size);
    }

    /**
     * Validates a sub-range [from, to) of a large resource.
     *
     * @param from start (inclusive)
     * @param to   end (exclusive)
     * @param size total size
     * @return the length of the range
     */
    public static long checkedRange(long from, long to, long size) {
        Objects.checkFromToIndex(from, to, size);
        return to - from;
    }

    /**
     * Demonstrates {@code refersTo} on a weak reference, without relying on the garbage collector.
     *
     * @return a description of three checks
     */
    public static String weakReferenceChecks() {
        Object cached = new Object();
        WeakReference<Object> ref = new WeakReference<>(cached);
        boolean pointsToCached = ref.refersTo(cached);
        boolean pointsToOther = ref.refersTo(new Object());
        ref.clear(); // what the GC does when the object becomes unreachable
        boolean cleared = ref.refersTo(null); // the idiomatic "has it been cleared?" test
        return "refersTo(cached)=" + pointsToCached + ", refersTo(other)=" + pointsToOther
                + ", after clear refersTo(null)=" + cleared;
    }

    /**
     * Copies a slice of {@code source} into {@code target} at an absolute index.
     *
     * @param target destination buffer
     * @param index  where to write in the destination
     * @param source source buffer
     * @param offset where to read in the source
     * @param length how many bytes
     * @return the destination's content as text (positions are unchanged)
     */
    public static String absolutePut(ByteBuffer target, int index, ByteBuffer source, int offset, int length) {
        target.put(index, source, offset, length);
        return new String(target.array(), StandardCharsets.US_ASCII);
    }

    /**
     * Defines {@link ClassDataTemplate} as a hidden class carrying {@code data} and asks it to
     * report its class data.
     *
     * @param data the object to attach to the hidden class
     * @return what the hidden class read back
     */
    @SuppressWarnings("unchecked")
    public static String hiddenClassWithData(String data) {
        try {
            byte[] bytes;
            try (InputStream in = SmallApisExample.class.getResourceAsStream("ClassDataTemplate.class")) {
                bytes = Objects.requireNonNull(in, "ClassDataTemplate.class").readAllBytes();
            }
            MethodHandles.Lookup hidden = MethodHandles.lookup()
                    .defineHiddenClassWithClassData(bytes, data, true);
            MethodHandle ctor = hidden.findConstructor(hidden.lookupClass(), MethodType.methodType(void.class));
            return ((Supplier<String>) ctor.invoke()).get();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
    }

    /**
     * The same template used as an ordinary class: no class data.
     *
     * @return "no class data"
     */
    public static String ordinaryClassWithoutData() {
        return new ClassDataTemplate().get();
    }

    /**
     * Prints a deterministic walkthrough.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Smaller Java 16 APIs ==");
        long fiveGiB = 5L * 1024 * 1024 * 1024;
        out.println("checkedOffset(4 GiB, 5 GiB)        = " + checkedOffset(4L * 1024 * 1024 * 1024, fiveGiB));
        try {
            checkedOffset(fiveGiB, fiveGiB);
        } catch (IndexOutOfBoundsException e) {
            // The message is not printed: the JDK formats its numbers in the default locale.
            out.println("checkedOffset(5 GiB, 5 GiB)        -> " + e.getClass().getSimpleName());
        }
        out.println("checkedRange(10, 20, 100)          = " + checkedRange(10, 20, 100));
        out.println("new IndexOutOfBoundsException(7L)  = " + new IndexOutOfBoundsException(7L).getMessage());
        out.println("weak reference: " + weakReferenceChecks());
        ByteBuffer target = ByteBuffer.wrap("..........".getBytes(StandardCharsets.US_ASCII));
        ByteBuffer source = ByteBuffer.wrap("abcdef".getBytes(StandardCharsets.US_ASCII));
        out.println("absolute put(3, src, 1, 4)         = " + absolutePut(target, 3, source, 1, 4)
                + " (positions: " + target.position() + ", " + source.position() + ")");
        out.println("hidden class with class data       = " + hiddenClassWithData("config=v16"));
        out.println("same template as ordinary class    = " + ordinaryClassWithoutData());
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
