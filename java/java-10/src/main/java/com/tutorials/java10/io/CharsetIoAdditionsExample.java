package com.tutorials.java10.io;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Formatter;
import java.util.List;
import java.util.Locale;
import java.util.Scanner;

/**
 * I/O additions in Java 10 (Standard): {@code Reader.transferTo(Writer)},
 * {@code ByteArrayOutputStream.toString(Charset)}, and {@link java.nio.charset.Charset}
 * overloads of the constructors and methods that used to take a charset <em>name</em>:
 * {@code PrintStream}, {@code PrintWriter}, {@code Scanner}, {@code Formatter},
 * {@code URLEncoder.encode} and {@code URLDecoder.decode}.
 *
 * <p><strong>Problem solved:</strong> the String-name variants ({@code "UTF-8"}) declare the
 * checked {@code UnsupportedEncodingException}, which can never happen for standard charsets but
 * still had to be caught or declared. The {@code Charset} variants take
 * {@code StandardCharsets.UTF_8}, are typo-proof and throw nothing checked. (Java 9's
 * {@code InputStream.transferTo} got its character-stream twin in {@code Reader.transferTo}.)
 *
 * <p>Common mistake: relying on the platform default charset by using the old one-argument
 * constructors ({@code new PrintStream(out)}, {@code new Scanner(in)}). Before Java 18 the
 * default depended on the operating system; always pass a charset explicitly.
 *
 * @author Animesh Kumar Dubey
 */
public final class CharsetIoAdditionsExample {

    private CharsetIoAdditionsExample() {
    }

    /**
     * Copies a Reader into a Writer in one call.
     *
     * @param text the text to copy
     * @return number of chars transferred and the copied text
     * @throws IOException never for in-memory streams
     */
    public static String copyChars(String text) throws IOException {
        var reader = new StringReader(text);
        var writer = new StringWriter();
        long count = reader.transferTo(writer); // Java 10: no manual char[] loop
        return count + " / " + writer;
    }

    /**
     * Writes non-ASCII text through a PrintStream with an explicit Charset and reads the bytes
     * back with ByteArrayOutputStream.toString(Charset).
     *
     * @param text text to round-trip
     * @return the decoded text and the number of encoded bytes
     */
    public static String printStreamRoundTrip(String text) {
        var bytes = new ByteArrayOutputStream();
        // Java 10 constructor: (OutputStream, autoFlush, Charset); no UnsupportedEncodingException.
        try (var out = new PrintStream(bytes, true, StandardCharsets.UTF_8)) {
            out.print(text);
        }
        // Java 10: toString(Charset) instead of toString("UTF-8") with its checked exception.
        return bytes.toString(StandardCharsets.UTF_8) + " (" + bytes.size() + " UTF-8 bytes)";
    }

    /**
     * The same bytes decoded with the wrong charset: what goes wrong when the charset is implicit.
     *
     * @param text text to encode as UTF-8
     * @return the text decoded as ISO-8859-1 (mojibake)
     */
    public static String wrongCharset(String text) {
        var bytes = new ByteArrayOutputStream();
        try (var out = new PrintWriter(bytes, true, StandardCharsets.UTF_8)) { // PrintWriter got it too
            out.print(text);
        }
        return bytes.toString(StandardCharsets.ISO_8859_1);
    }

    /**
     * Reads words with a Scanner over UTF-8 bytes, using the Java 10 Scanner(InputStream, Charset).
     *
     * @param text the text
     * @return the tokens
     */
    public static List<String> scanWords(String text) {
        var in = new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));
        var words = new ArrayList<String>();
        try (var scanner = new Scanner(in, StandardCharsets.UTF_8)) {
            while (scanner.hasNext()) {
                words.add(scanner.next());
            }
        }
        return words;
    }

    /**
     * Formats into bytes with Formatter(OutputStream, Charset, Locale).
     *
     * @param amount a number to format
     * @return the formatted text decoded back
     */
    public static String formatPrice(double amount) {
        var bytes = new ByteArrayOutputStream();
        // Locale.ROOT keeps the decimal separator a '.', whatever the machine's locale is.
        try (var f = new Formatter(bytes, StandardCharsets.UTF_8, Locale.ROOT)) {
            f.format("Preis: %.2f \u20ac", amount);
        }
        return bytes.toString(StandardCharsets.UTF_8);
    }

    /**
     * URL-encodes and decodes with a Charset (Java 10 overloads).
     *
     * @param value raw value
     * @return encoded form and the decoded round trip
     */
    public static String urlEncoding(String value) {
        String encoded = URLEncoder.encode(value, StandardCharsets.UTF_8);
        String decoded = URLDecoder.decode(encoded, StandardCharsets.UTF_8);
        return encoded + " -> " + decoded;
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("== Charset-based I/O and Reader.transferTo (Standard in Java 10) ==");
        try {
            out.println("Reader.transferTo: " + copyChars("chars, not bytes"));
        } catch (IOException e) {
            out.println("unexpected: " + e);
        }
        out.println("PrintStream(.., UTF_8) + toString(UTF_8): " + printStreamRoundTrip("Grüße"));
        out.println("UTF-8 bytes of \"Grün\" read as ISO-8859-1: " + wrongCharset("Grün"));
        out.println("Scanner(in, UTF_8): " + scanWords("naïve café\nüber"));
        out.println("Formatter(out, UTF_8, ROOT): " + formatPrice(9.5));
        out.println("URLEncoder/Decoder with Charset: " + urlEncoding("a b&c=ü"));
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
