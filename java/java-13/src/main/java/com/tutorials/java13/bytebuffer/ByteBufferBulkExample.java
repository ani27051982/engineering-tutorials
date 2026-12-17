package com.tutorials.java13.bytebuffer;

import java.io.PrintStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * Absolute bulk {@code get}/{@code put} and {@code slice(index, length)} on NIO buffers (Java 13).
 *
 * <p>A buffer has a <i>position</i>. "Relative" methods read or write at the position and move it;
 * "absolute" methods take an index and leave the position alone. Until Java 13 the absolute
 * methods only handled one element ({@code get(int)}, {@code put(int, byte)}): copying a range
 * at an index meant saving the position, moving it, doing a relative bulk copy and restoring it,
 * which is noisy and not safe to share between threads. Java 13 adds:
 * <ul>
 *   <li>{@code get(int index, byte[] dst)} / {@code get(int index, byte[] dst, int off, int len)}</li>
 *   <li>{@code put(int index, byte[] src)} / {@code put(int index, byte[] src, int off, int len)}</li>
 *   <li>{@code slice(int index, int length)}: a view of a range, independent of the position</li>
 * </ul>
 * (also on {@code CharBuffer}, {@code IntBuffer}, {@code LongBuffer}... with their element types).
 *
 * <p>Status: Standard (new API in Java 13).
 *
 * @author Animesh Kumar Dubey
 */
public final class ByteBufferBulkExample {

    private ByteBufferBulkExample() {
    }

    /** Reads {@code length} bytes at {@code index} without touching the buffer's position. */
    public static byte[] readAt(ByteBuffer buffer, int index, int length) {
        byte[] dst = new byte[length];
        buffer.get(index, dst); // absolute bulk get, new in 13
        return dst;
    }

    /** Writes {@code src} at {@code index} without touching the buffer's position. */
    public static void writeAt(ByteBuffer buffer, int index, byte[] src) {
        buffer.put(index, src); // absolute bulk put, new in 13
    }

    /** The pre-13 way, for contrast: save, move, copy, restore the position. */
    public static byte[] readAtJava12(ByteBuffer buffer, int index, int length) {
        byte[] dst = new byte[length];
        int saved = buffer.position();
        buffer.position(index);
        buffer.get(dst);
        buffer.position(saved);
        return dst;
    }

    /** A view of bytes [index, index + length): shares content, has its own position and limit. */
    public static ByteBuffer view(ByteBuffer buffer, int index, int length) {
        return buffer.slice(index, length);
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("[STANDARD in Java 13] ByteBuffer absolute bulk get/put and slice(index, length)");
        ByteBuffer buffer = ByteBuffer.wrap("HEADERpayload!".getBytes(StandardCharsets.US_ASCII));
        buffer.position(3);
        out.println("position before = " + buffer.position());
        out.println("get(6, byte[7]) = " + new String(readAt(buffer, 6, 7), StandardCharsets.US_ASCII));
        writeAt(buffer, 0, "hdr".getBytes(StandardCharsets.US_ASCII));
        out.println("after put(0, \"hdr\"): " + new String(buffer.array(), StandardCharsets.US_ASCII));
        out.println("position after  = " + buffer.position() + " (unchanged)");
        ByteBuffer slice = view(buffer, 6, 7);
        out.println("slice(6, 7): position=" + slice.position() + " limit=" + slice.limit() + " capacity=" + slice.capacity());
        slice.put(0, (byte) 'P');
        out.println("writing through the slice changes the original: " + new String(buffer.array(), StandardCharsets.US_ASCII));
        out.println("Java 12 style read gives the same bytes: "
                + Arrays.equals(readAt(buffer, 6, 7), readAtJava12(buffer, 6, 7)));
        try {
            readAt(buffer, 10, 10);
        } catch (IndexOutOfBoundsException e) {
            out.println("get(10, byte[10]) past the limit -> IndexOutOfBoundsException");
        }
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
