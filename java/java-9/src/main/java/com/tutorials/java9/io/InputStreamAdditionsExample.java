package com.tutorials.java9.io;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;

/**
 * {@link InputStream} additions in Java 9 (Standard): {@code transferTo(OutputStream)},
 * {@code readAllBytes()} and {@code readNBytes(byte[], int, int)}.
 *
 * <p><strong>Problem solved:</strong> copying a stream used to need the same hand-written loop
 * everywhere ({@code while ((n = in.read(buf)) > 0) out.write(buf, 0, n);}) or a library such as
 * Commons IO. Now:
 * <ul>
 *   <li>{@code in.transferTo(out)}: copies everything, returns the byte count.</li>
 *   <li>{@code in.readAllBytes()}: reads to the end into a byte array (fine for small/medium inputs;
 *       do not use it for unbounded data).</li>
 *   <li>{@code in.readNBytes(buf, off, len)}: blocks until {@code len} bytes are read or the stream
 *       ends, unlike {@code read}, which may return fewer bytes at any time.</li>
 * </ul>
 * None of them closes the streams; that stays the caller's job.
 *
 * @author Animesh Kumar Dubey
 */
public final class InputStreamAdditionsExample {

    private InputStreamAdditionsExample() {
    }

    /** A stream that returns at most {@code chunk} bytes per read call, like a slow network socket. */
    public static final class TricklingInputStream extends InputStream {
        private final InputStream delegate;
        private final int chunk;

        /**
         * Wraps a stream.
         *
         * @param data the bytes to serve
         * @param chunk the maximum bytes per read
         */
        public TricklingInputStream(byte[] data, int chunk) {
            this.delegate = new ByteArrayInputStream(data);
            this.chunk = chunk;
        }

        @Override
        public int read() throws IOException {
            return delegate.read();
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            return delegate.read(b, off, Math.min(len, chunk));
        }
    }

    /**
     * Copies a stream to a byte array with transferTo.
     *
     * @param text the source text
     * @return "bytes copied / text"
     */
    public static String copy(String text) {
        try (InputStream in = new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            long n = in.transferTo(out);
            return n + " / " + out.toString(StandardCharsets.UTF_8.name());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * readAllBytes on a trickling stream still gets everything.
     *
     * @param text the source text
     * @param chunk bytes per read
     * @return the text read back
     */
    public static String readAll(String text, int chunk) {
        try (InputStream in = new TricklingInputStream(text.getBytes(StandardCharsets.UTF_8), chunk)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * read vs readNBytes on a stream that delivers 3 bytes at a time.
     *
     * @return how many bytes each call returned when asked for 8
     */
    public static String readVersusReadNBytes() {
        byte[] data = "0123456789".getBytes(StandardCharsets.US_ASCII);
        try (InputStream a = new TricklingInputStream(data, 3); InputStream b = new TricklingInputStream(data, 3)) {
            byte[] buf = new byte[8];
            int plain = a.read(buf, 0, 8);         // may return fewer: here 3
            int full = b.readNBytes(buf, 0, 8);    // loops until 8 (or end of stream)
            int tail = b.readNBytes(buf, 0, 8);    // only 2 left: returns 2
            int atEnd = b.readNBytes(buf, 0, 8);   // end of stream: 0, never -1
            return "read=" + plain + ", readNBytes=" + full + ", then " + tail + ", then " + atEnd;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("== InputStream additions (Standard in Java 9) ==");
        out.println("transferTo: " + copy("stream me"));
        out.println("readAllBytes with 2-byte reads: " + readAll("trickle", 2));
        out.println(readVersusReadNBytes());
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
