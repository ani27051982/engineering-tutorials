package com.tutorials.java18.utf8default;

import java.io.ByteArrayOutputStream;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.IOException;
import java.io.PrintStream;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * JEP 400 (Standard in Java 18): UTF-8 is the default charset on every platform.
 *
 * <p>Before Java 18 the "default charset" came from the operating system: UTF-8 on most Linux
 * and macOS machines, but windows-1252 (or another code page) on Windows. Every API that takes
 * no charset argument used it: {@code FileReader}, {@code FileWriter}, {@code new String(bytes)},
 * {@code String.getBytes()}, {@code InputStreamReader}, {@code Scanner}... So the same program
 * could write a file on Linux that it could not read back correctly on Windows.
 *
 * <p>Since Java 18 {@link Charset#defaultCharset()} is UTF-8 everywhere. Two system properties
 * remain for the rare cases that need the old behaviour:
 * <ul>
 *   <li>{@code file.encoding} is now "UTF-8" by default; starting the JVM with
 *       {@code -Dfile.encoding=COMPAT} brings back the pre-18 platform-dependent default.</li>
 *   <li>{@code native.encoding} (added in Java 17) always reports what the operating system
 *       would have chosen, so code that really talks to the OS (a console, a legacy file) can
 *       still ask for it explicitly.</li>
 * </ul>
 * Java 18 also added two small charset APIs, shown here: {@link PrintStream#charset()} and
 * {@link Charset#forName(String, Charset)} (look-up with a fallback instead of an exception).
 *
 * @author Animesh Kumar Dubey
 */
public final class Utf8ByDefault {

    /** A string with characters outside ASCII and Latin-1, so a wrong charset would corrupt it. */
    public static final String SAMPLE = "Grüße, Καλημέρα, नमस्ते ☕";

    private Utf8ByDefault() {
    }

    /** The JVM-wide default charset: UTF-8 on Java 18+ unless {@code -Dfile.encoding=COMPAT}. */
    public static Charset defaultCharset() {
        return Charset.defaultCharset();
    }

    /** Value of the {@code file.encoding} property: "UTF-8" by default since Java 18. */
    public static String fileEncoding() {
        return System.getProperty("file.encoding");
    }

    /**
     * Value of {@code native.encoding}: the charset the OS would pick (for example
     * "ANSI_X3.4-1968" in a bare POSIX locale or "Cp1252" on Windows). It varies by machine.
     */
    public static String nativeEncoding() {
        return System.getProperty("native.encoding");
    }

    /**
     * Writes {@code text} with {@link FileWriter} and reads it back with {@link FileReader},
     * both WITHOUT naming a charset. On Java 18+ both use UTF-8, so the round trip is lossless
     * on every OS, and the bytes on disk are exactly the UTF-8 encoding of the text.
     *
     * @return the text as read back from the file
     */
    public static String roundTripWithoutCharset(Path file, String text) {
        try {
            // No charset argument: this used to mean "whatever the OS uses".
            try (Writer writer = new FileWriter(file.toFile())) {
                writer.write(text);
            }
            StringBuilder back = new StringBuilder();
            try (Reader reader = new FileReader(file.toFile())) {
                char[] buffer = new char[64];
                int n;
                while ((n = reader.read(buffer)) != -1) {
                    back.append(buffer, 0, n);
                }
            }
            return back.toString();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** True if the file holds exactly the UTF-8 bytes of {@code text} (proves which charset was used). */
    public static boolean fileIsUtf8(Path file, String text) {
        try {
            byte[] onDisk = Files.readAllBytes(file);
            return java.util.Arrays.equals(onDisk, text.getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** {@code String.getBytes()} with no argument now always produces UTF-8 bytes. */
    public static int defaultEncodedLength(String text) {
        return text.getBytes().length;
    }

    /**
     * Java 18 API: {@link PrintStream#charset()} tells which charset a print stream encodes with.
     * A PrintStream built without a charset now uses the default charset, i.e. UTF-8.
     */
    public static Charset charsetOfNewPrintStream() {
        return new PrintStream(new ByteArrayOutputStream()).charset();
    }

    /**
     * Java 18 API: {@link Charset#forName(String, Charset)} returns {@code fallback} for an
     * unknown, unsupported or even syntactically illegal name, where the one-argument
     * {@code forName} throws {@code UnsupportedCharsetException} or
     * {@code IllegalCharsetNameException}. Only a {@code null} name is still an error.
     */
    public static Charset lookupOrFallback(String name, Charset fallback) {
        return Charset.forName(name, fallback);
    }

    /** Prints the walkthrough (only machine-independent facts, so it can be compared to a golden file). */
    public static void demo(PrintStream out) {
        out.println("[STANDARD in Java 18, JEP 400] UTF-8 by default");
        out.println("Charset.defaultCharset() = " + defaultCharset());
        out.println("file.encoding            = " + fileEncoding());
        out.println("native.encoding is set   = " + (nativeEncoding() != null) + " (its value depends on the OS)");
        out.println("sample                   = " + SAMPLE);
        out.println("sample.length()          = " + SAMPLE.length() + " chars");
        out.println("sample.getBytes().length = " + defaultEncodedLength(SAMPLE) + " bytes (UTF-8)");
        try {
            Path file = Files.createTempFile("utf8-default", ".txt");
            try {
                String back = roundTripWithoutCharset(file, SAMPLE);
                out.println("FileWriter/FileReader round trip without a charset equal = " + back.equals(SAMPLE));
                out.println("bytes on disk are UTF-8 = " + fileIsUtf8(file, SAMPLE));
            } finally {
                Files.deleteIfExists(file);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        out.println("new PrintStream(bytes).charset() = " + charsetOfNewPrintStream());
        out.println("Charset.forName(\"no-such-charset\", ISO_8859_1) = "
                + lookupOrFallback("no-such-charset", StandardCharsets.ISO_8859_1));
        out.println("Charset.forName(\"utf8\", ISO_8859_1) = " + lookupOrFallback("utf8", StandardCharsets.ISO_8859_1));
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
