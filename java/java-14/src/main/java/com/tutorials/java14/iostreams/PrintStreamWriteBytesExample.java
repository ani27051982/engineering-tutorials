package com.tutorials.java14.iostreams;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;

/**
 * {@code PrintStream.writeBytes(byte[])} and {@code PrintStream.write(byte[])} (Java 14).
 *
 * <p>{@code PrintStream} never throws {@link IOException}: it records errors in a flag that
 * {@code checkError()} reports. But {@code write(byte[])} was inherited from
 * {@link java.io.FilterOutputStream} and still DECLARED {@code throws IOException}, so writing a
 * whole byte array to {@code System.out} needed a pointless try/catch. Java 14 adds:
 * <ul>
 *   <li>{@code writeBytes(byte[] buf)}: writes every byte, declares no exception (like the other
 *       PrintStream methods, errors go to {@code checkError()}).</li>
 *   <li>an override of {@code write(byte[] buf)} that documents the PrintStream behaviour (it still
 *       declares {@code IOException} for compatibility).</li>
 * </ul>
 * Raw bytes are written as they are, with no charset conversion, unlike {@code print(String)}.
 *
 * <p>Status: Standard (new API in Java 14).
 *
 * @author Animesh Kumar Dubey
 */
public final class PrintStreamWriteBytesExample {

    private PrintStreamWriteBytesExample() {
    }

    /** Writes raw bytes to a PrintStream without any try/catch: that is the point of writeBytes. */
    public static void emit(PrintStream target, byte[] raw) {
        target.writeBytes(raw);
    }

    /** Captures what {@link #emit} writes, as a byte array. */
    public static byte[] capture(byte[] raw) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (PrintStream stream = new PrintStream(bytes, true, StandardCharsets.UTF_8)) {
            emit(stream, raw);
        }
        return bytes.toByteArray();
    }

    /**
     * Writes to a stream whose target fails: no exception reaches the caller, but checkError()
     * turns true. That is PrintStream's contract, and writeBytes follows it.
     */
    public static boolean errorIsFlaggedNotThrown() {
        PrintStream broken = new PrintStream(new java.io.OutputStream() {
            @Override
            public void write(int b) throws IOException {
                throw new IOException("disk full");
            }

            @Override
            public void write(byte[] b, int off, int len) throws IOException {
                throw new IOException("disk full");
            }
        });
        broken.writeBytes(new byte[] {1, 2, 3});
        return broken.checkError();
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("[STANDARD in Java 14] PrintStream.writeBytes(byte[]) needs no try/catch");
        byte[] utf8 = "h\u00e9llo\n".getBytes(StandardCharsets.UTF_8);
        out.println("bytes in: " + utf8.length + ", bytes out: " + capture(utf8).length + " (copied as they are)");
        out.print("writeBytes to this stream: ");
        emit(out, "raw line\n".getBytes(StandardCharsets.US_ASCII));
        out.println("failure is flagged by checkError(): " + errorIsFlaggedNotThrown());
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
