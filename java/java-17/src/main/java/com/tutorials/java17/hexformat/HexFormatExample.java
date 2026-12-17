package com.tutorials.java17.hexformat;

import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HexFormat;

/**
 * {@link HexFormat} (STANDARD API, new in Java 17).
 *
 * <p>Every project used to carry its own hex helper (or pull in a library) for checksums, keys,
 * MAC addresses and protocol dumps. {@code java.util.HexFormat} is the JDK's immutable, thread-safe
 * formatter/parser for hexadecimal:
 * <ul>
 *   <li>{@code HexFormat.of()}: plain lower-case, no delimiter ({@code "cafe01"});</li>
 *   <li>{@code HexFormat.ofDelimiter(":")}, {@code withUpperCase()}, {@code withPrefix("0x")},
 *       {@code withSuffix(...)}: configure byte-array formatting;</li>
 *   <li>{@code formatHex(bytes)} / {@code parseHex(text)} for byte arrays;</li>
 *   <li>{@code toHexDigits(int|long|short|byte|char)} for primitives (fixed width, no prefix) and
 *       the static {@code fromHexDigits(...)}, {@code fromHexDigitsToLong(...)}, {@code isHexDigit(...)}.</li>
 * </ul>
 * Prefix/suffix/delimiter apply only to byte-array formatting and parsing, never to
 * {@code toHexDigits}. {@code parseHex} accepts both cases and rejects anything malformed.
 *
 * @author Animesh Kumar Dubey
 */
public final class HexFormatExample {

    private HexFormatExample() {
    }

    /**
     * Formats a MAC address: upper case, colon-delimited.
     *
     * @param mac six bytes
     * @return e.g. {@code "00:1A:2B:3C:4D:5E"}
     */
    public static String macAddress(byte[] mac) {
        return HexFormat.ofDelimiter(":").withUpperCase().formatHex(mac);
    }

    /**
     * Parses a MAC address written with colons.
     *
     * @param text e.g. {@code "00:1a:2b:3c:4d:5e"}
     * @return the bytes
     * @throws IllegalArgumentException if the text is not six colon-separated hex pairs
     */
    public static byte[] parseMac(String text) {
        byte[] bytes = HexFormat.ofDelimiter(":").parseHex(text);
        if (bytes.length != 6) {
            throw new IllegalArgumentException("a MAC address has 6 bytes, got " + bytes.length);
        }
        return bytes;
    }

    /**
     * Formats bytes as a C-style array initializer.
     *
     * @param bytes bytes
     * @return e.g. {@code "0x48, 0x69"}
     */
    public static String cArray(byte[] bytes) {
        // The prefix goes before EVERY byte and the delimiter between bytes.
        return HexFormat.ofDelimiter(", ").withPrefix("0x").formatHex(bytes);
    }

    /**
     * An int as exactly eight hex digits.
     *
     * @param value any int
     * @return e.g. {@code "000000ff"}
     */
    public static String int32(int value) {
        return HexFormat.of().toHexDigits(value);
    }

    /**
     * Parses up to 8 hex digits into an int (no prefix allowed).
     *
     * @param digits hex digits
     * @return the value
     */
    public static int parseInt32(String digits) {
        return HexFormat.fromHexDigits(digits);
    }

    /**
     * A classic hex dump: 8 bytes per line, offset, hex, and printable characters.
     *
     * @param data bytes to dump
     * @return the dump, one line per 8 bytes
     */
    public static String dump(byte[] data) {
        HexFormat hex = HexFormat.ofDelimiter(" ");
        StringBuilder sb = new StringBuilder();
        for (int offset = 0; offset < data.length; offset += 8) {
            int end = Math.min(offset + 8, data.length);
            byte[] row = Arrays.copyOfRange(data, offset, end);
            sb.append(HexFormat.of().toHexDigits((short) offset)).append("  ");
            sb.append(String.format("%-23s", hex.formatHex(row))).append("  |");
            for (byte b : row) {
                sb.append(b >= 32 && b < 127 ? (char) b : '.');
            }
            sb.append("|\n");
        }
        return sb.toString();
    }

    /**
     * Prints a deterministic walkthrough.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== HexFormat (Java 17) ==");
        byte[] mac = {0x00, 0x1a, 0x2b, 0x3c, 0x4d, 0x5e};
        out.println("HexFormat.of().formatHex(mac) = " + HexFormat.of().formatHex(mac));
        out.println("macAddress(mac)               = " + macAddress(mac));
        out.println("parseMac(\"de:ad:be:ef:00:01\") = " + Arrays.toString(parseMac("de:ad:be:ef:00:01")));
        out.println("cArray(\"Hi!\")                 = " + cArray("Hi!".getBytes(StandardCharsets.US_ASCII)));
        out.println("int32(255)                    = " + int32(255));
        out.println("int32(-1)                     = " + int32(-1));
        out.println("toHexDigits((byte) 10)        = " + HexFormat.of().toHexDigits((byte) 10));
        out.println("toHexDigits(0xCAFEL, 4)       = " + HexFormat.of().withUpperCase().toHexDigits(0xCAFEL, 4));
        out.println("parseInt32(\"7fffffff\")        = " + parseInt32("7fffffff"));
        out.println("isHexDigit('g')               = " + HexFormat.isHexDigit('g'));
        try {
            HexFormat.of().parseHex("abc");
        } catch (IllegalArgumentException e) {
            out.println("parseHex(\"abc\") (odd length)  -> IllegalArgumentException");
        }
        out.println("dump(\"HexFormat is in java.util!\"):");
        out.print(dump("HexFormat is in java.util!".getBytes(StandardCharsets.US_ASCII)));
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
