package com.tutorials.java12.iostreams;

import java.io.ByteArrayInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;

/**
 * {@code InputStream.skipNBytes(long)} (Java 12): skip EXACTLY n bytes or fail.
 *
 * <p>The old {@code skip(n)} may skip fewer bytes than asked (it returns how many it skipped) and
 * says nothing at end of stream, so correct code needed a loop. {@code skipNBytes(n)} loops for you
 * and throws {@link EOFException} if the stream ends first. Use it when you parse a binary format
 * and need to jump over a header or a field of known length.
 *
 * <p>Status: Standard (new API in Java 12).
 *
 * @author Animesh Kumar Dubey
 */
public final class SkipNBytesExample {

    private SkipNBytesExample() {
    }

    /**
     * Reads a tiny "record": a 4-byte header that is skipped, then the payload as UTF-8 text.
     *
     * @throws EOFException when the data is shorter than the header
     */
    public static String payloadAfterHeader(byte[] record) throws IOException {
        try (InputStream in = new ByteArrayInputStream(record)) {
            in.skipNBytes(4); // exactly 4 bytes, or EOFException
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    /** The old {@code skip}: quietly skips fewer bytes at end of stream and reports the count. */
    public static long legacySkip(byte[] data, long n) {
        try (InputStream in = new ByteArrayInputStream(data)) {
            return in.skip(n);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("[STANDARD in Java 12] InputStream.skipNBytes");
        byte[] record = "HDR:payload".getBytes(StandardCharsets.UTF_8);
        try {
            out.println("payloadAfterHeader(\"HDR:payload\") = " + payloadAfterHeader(record));
            out.println("legacy skip(10) on 3 bytes returned " + legacySkip(new byte[3], 10) + " (no error)");
            payloadAfterHeader(new byte[] {1, 2});
        } catch (EOFException e) {
            out.println("skipNBytes(4) on 2 bytes -> EOFException");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
