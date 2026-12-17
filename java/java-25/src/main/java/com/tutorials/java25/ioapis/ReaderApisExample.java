package com.tutorials.java25.ioapis;

import java.io.IOException;
import java.io.PrintStream;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.nio.CharBuffer;
import java.util.List;

/**
 * Small text-I/O additions of Java 25 (API additions, no JEP):
 * <ul>
 *   <li>{@link Reader#readAllAsString()}: read everything that is left into one String;</li>
 *   <li>{@link Reader#readAllLines()}: read the rest as lines, like {@code Files.readAllLines}
 *       but for any Reader (line terminators \n, \r and \r\n are recognised and dropped);</li>
 *   <li>{@link CharSequence#getChars(int, int, char[], int)}: bulk-copy characters from any
 *       CharSequence (String, StringBuilder, CharBuffer...) into an array. Before, only String
 *       and StringBuilder had it, so generic code looped over {@code charAt}.</li>
 *   <li>the system property {@code stdin.encoding}: the charset to use for {@code System.in}
 *       (it can differ from {@code stdout.encoding} and {@code file.encoding}).</li>
 * </ul>
 * {@link Reader#of(CharSequence)} (Java 24) gives a Reader over a String without
 * {@code StringReader}, which keeps the examples short.
 *
 * @author Animesh Kumar Dubey
 */
public final class ReaderApisExample {

    private ReaderApisExample() {
    }

    /**
     * Reads a whole Reader as one String (the Reader is closed afterwards).
     *
     * @param text the source text
     * @return the same text, read through a Reader
     */
    public static String readAll(String text) {
        try (Reader reader = Reader.of(text)) {
            return reader.readAllAsString();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Reads the rest of a Reader as lines after consuming {@code skip} characters, which shows
     * that both methods read from the current position, not from the start.
     *
     * @param text the source text
     * @param skip characters to skip first
     * @return the remaining lines
     */
    public static List<String> linesAfter(String text, int skip) {
        try (Reader reader = Reader.of(text)) {
            reader.skip(skip);
            return reader.readAllLines();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Copies a range of any CharSequence into a new array with the new default method.
     *
     * @param sequence the source (a CharBuffer in the demo, which had no such method before)
     * @param start first index, inclusive
     * @param end last index, exclusive
     * @return the copied characters
     * @throws IndexOutOfBoundsException if the range is invalid
     */
    public static char[] copyRange(CharSequence sequence, int start, int end) {
        char[] target = new char[end - start];
        sequence.getChars(start, end, target, 0);
        return target;
    }

    /**
     * The charset name the JDK chose for standard input.
     *
     * @return value of the {@code stdin.encoding} property
     */
    public static String stdinEncoding() {
        return System.getProperty("stdin.encoding");
    }

    /**
     * Prints the walkthrough (stdin.encoding is not printed: it depends on the terminal).
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Reader.readAllAsString / readAllLines, CharSequence.getChars (Java 25) ==");
        out.println("readAllAsString -> \"" + readAll("one\ntwo").replace("\n", "\\n") + "\"");
        out.println("readAllLines after skipping 4 chars of \"one\\ntwo\\r\\nthree\" -> " + linesAfter("one\ntwo\r\nthree", 4));
        out.println("CharBuffer.wrap(\"structured\").getChars(0, 6) -> " + new String(copyRange(CharBuffer.wrap("structured"), 0, 6)));
        out.println("stdin.encoding property is set: " + (stdinEncoding() != null));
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
