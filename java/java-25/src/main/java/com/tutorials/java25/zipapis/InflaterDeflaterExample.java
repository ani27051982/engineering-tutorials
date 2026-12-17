package com.tutorials.java25.zipapis;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

/**
 * {@link Deflater} and {@link Inflater} implement {@link AutoCloseable} since Java 25 (API change,
 * no JEP), so they can live in try-with-resources.
 *
 * <p>The problem: both hold native zlib memory that is released only by {@code end()}. Forgetting
 * {@code end()} (easy when an exception is thrown) leaked native memory until the GC's cleaner
 * ran. Now {@code close()} (which calls {@code end()}) is called automatically.
 *
 * @author Animesh Kumar Dubey
 */
public final class InflaterDeflaterExample {

    private InflaterDeflaterExample() {
    }

    /**
     * Compresses bytes with zlib.
     *
     * @param input data to compress
     * @return compressed data
     */
    public static byte[] compress(byte[] input) {
        try (Deflater deflater = new Deflater(Deflater.BEST_COMPRESSION)) { // closed -> end()
            deflater.setInput(input);
            deflater.finish();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[256];
            while (!deflater.finished()) {
                out.write(buffer, 0, deflater.deflate(buffer));
            }
            return out.toByteArray();
        }
    }

    /**
     * Decompresses zlib data.
     *
     * @param compressed data from {@link #compress(byte[])}
     * @return the original bytes
     * @throws DataFormatException if the data is not valid zlib
     */
    public static byte[] decompress(byte[] compressed) throws DataFormatException {
        try (Inflater inflater = new Inflater()) {
            inflater.setInput(compressed);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[256];
            while (!inflater.finished()) {
                int n = inflater.inflate(buffer);
                // No output, not finished and no input left: the stream was cut short.
                if (n == 0 && !inflater.finished() && inflater.needsInput()) {
                    throw new DataFormatException("truncated input");
                }
                out.write(buffer, 0, n);
            }
            return out.toByteArray();
        }
    }

    /**
     * Shows that a closed Deflater refuses further use: {@code close()} released the native
     * zlib stream, so the next compression call fails instead of touching freed memory.
     *
     * @return the exception type thrown by using it after close
     */
    public static String useAfterClose() {
        Deflater deflater = new Deflater();
        deflater.close();
        // close() is idempotent: a second call (e.g. an explicit end() plus try-with-resources)
        // is harmless.
        deflater.close();
        try {
            deflater.setInput(new byte[1]); // only stores the array, no native call yet
            deflater.finish();
            deflater.deflate(new byte[16]); // needs the native stream -> fails
            return "no exception";
        } catch (NullPointerException | IllegalStateException e) {
            return e.getClass().getSimpleName();
        }
    }

    /**
     * Prints the walkthrough (sizes are deterministic for a fixed input and level).
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Deflater / Inflater are AutoCloseable (Java 25) ==");
        byte[] text = "java ".repeat(40).getBytes(StandardCharsets.UTF_8);
        byte[] compressed = compress(text);
        out.println("compressed " + text.length + " bytes of repeated text");
        out.println("smaller after compression: " + (compressed.length < text.length));
        try {
            out.println("round trip equal: " + new String(decompress(compressed), StandardCharsets.UTF_8).equals(new String(text, StandardCharsets.UTF_8)));
        } catch (DataFormatException e) {
            throw new IllegalStateException(e);
        }
        out.println("deflate after close -> " + useAfterClose());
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
