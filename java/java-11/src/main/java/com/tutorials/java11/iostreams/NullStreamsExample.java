package com.tutorials.java11.iostreams;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.io.Reader;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;

/**
 * I/O additions in Java 11: "null" streams, {@code InputStream.readNBytes(int)} and
 * {@code ByteArrayOutputStream.writeBytes(byte[])}.
 *
 * <ul>
 *   <li>{@code InputStream.nullInputStream()}, {@code OutputStream.nullOutputStream()},
 *       {@code Reader.nullReader()}, {@code Writer.nullWriter()}: ready-made streams that are
 *       always empty / discard everything. Handy defaults ("no input", "no logging") and test
 *       doubles, instead of writing a throw-away anonymous class.</li>
 *   <li>The null streams still honour {@code close()}: using one after closing it throws
 *       {@code IOException}, just like a real stream.</li>
 *   <li>{@code readNBytes(int len)} returns up to {@code len} bytes as a new array (Java 9 only
 *       had the variant that fills an array you pass in).</li>
 *   <li>{@code ByteArrayOutputStream.writeBytes(byte[])} writes a whole array and, unlike the
 *       inherited {@code write(byte[])}, declares no {@code IOException}.</li>
 * </ul>
 *
 * <p>Status: Standard (new API in Java 11).
 *
 * @author Animesh Kumar Dubey
 */
public final class NullStreamsExample {

    private NullStreamsExample() {
    }

    /**
     * Copies input to output and returns how many bytes moved; works with any streams,
     * including the null ones.
     */
    public static long copy(InputStream in, OutputStream out) {
        try {
            return in.transferTo(out);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** A "report" writer: callers that do not want the report pass {@code Writer.nullWriter()}. */
    public static int writeReport(Writer sink, String... lines) {
        try {
            for (String line : lines) {
                sink.write(line);
                sink.write('\n');
            }
            sink.flush();
            return lines.length;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Reads everything from a Reader; {@code Reader.nullReader()} gives "". */
    public static String readAll(Reader reader) {
        StringWriter text = new StringWriter();
        try {
            reader.transferTo(text); // Reader.transferTo arrived in Java 10
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return text.toString();
    }

    /** Reads the first {@code n} bytes of {@code data} with {@code readNBytes(int)}. */
    public static byte[] head(byte[] data, int n) {
        try (InputStream in = new ByteArrayInputStream(data)) {
            return in.readNBytes(n); // returns fewer bytes if the stream ends first
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Builds bytes with {@code ByteArrayOutputStream.writeBytes}: no try/catch needed. */
    public static byte[] concat(byte[] first, byte[] second) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        bytes.writeBytes(first);
        bytes.writeBytes(second);
        return bytes.toByteArray();
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("[STANDARD in Java 11] null streams, readNBytes(int), writeBytes(byte[])");
        out.println("copy(nullInputStream, buffer) moved " + copy(InputStream.nullInputStream(), new ByteArrayOutputStream()) + " bytes");
        byte[] payload = "payload".getBytes(StandardCharsets.UTF_8);
        out.println("copy(data, nullOutputStream) moved " + copy(new ByteArrayInputStream(payload), OutputStream.nullOutputStream()) + " bytes (and kept none)");
        out.println("writeReport(nullWriter, 3 lines) = " + writeReport(Writer.nullWriter(), "a", "b", "c") + " lines written, nothing stored");
        out.println("readAll(nullReader) = \"" + readAll(Reader.nullReader()) + "\"");
        out.println("readNBytes(4) of \"payload\" = " + new String(head(payload, 4), StandardCharsets.UTF_8));
        out.println("readNBytes(99) of \"payload\" = " + head(payload, 99).length + " bytes (stream ended first)");
        out.println("writeBytes + writeBytes = " + new String(concat("java".getBytes(StandardCharsets.UTF_8), "11".getBytes(StandardCharsets.UTF_8)), StandardCharsets.UTF_8));
        try {
            Reader closed = Reader.nullReader();
            closed.close();
            closed.read();
            out.println("read after close worked?!");
        } catch (IOException e) {
            out.println("nullReader().read() after close() throws IOException");
        }
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
