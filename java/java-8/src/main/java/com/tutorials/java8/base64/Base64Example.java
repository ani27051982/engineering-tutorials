package com.tutorials.java8.base64;

import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

/**
 * {@link Base64} (JEP 135 "Base64 Encoding &amp; Decoding", Standard in Java 8).
 *
 * <p><strong>Problem solved:</strong> before Java 8 there was no public Base64 API. People used
 * the internal {@code sun.misc.BASE64Encoder} (unsupported, removed later) or a library.
 * {@code java.util.Base64} offers three alphabets, each with an encoder and a decoder:
 * <ul>
 *   <li>{@code getEncoder()}: basic RFC 4648 alphabet ({@code A-Z a-z 0-9 + /}), no line breaks.</li>
 *   <li>{@code getUrlEncoder()}: URL- and filename-safe alphabet ({@code -} and {@code _} instead of
 *       {@code +} and {@code /}), for tokens in URLs (e.g. JWT uses it without padding).</li>
 *   <li>{@code getMimeEncoder()}: lines of at most 76 characters separated by CRLF, for e-mail.</li>
 * </ul>
 * {@code withoutPadding()} drops the trailing {@code =}. Decoders reject characters outside their
 * alphabet with {@link IllegalArgumentException} (the MIME decoder ignores them instead).
 *
 * <p>Always say which charset turns text into bytes; here UTF-8.
 *
 * @author Animesh Kumar Dubey
 */
public final class Base64Example {

    private Base64Example() {
    }

    /**
     * Basic encoding of UTF-8 text.
     *
     * @param text the text
     * @return its Base64 form
     */
    public static String encode(String text) {
        return Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Basic decoding back to UTF-8 text.
     *
     * @param base64 Base64 text
     * @return the decoded text
     * @throws IllegalArgumentException if the input is not valid Base64
     */
    public static String decode(String base64) {
        return new String(Base64.getDecoder().decode(base64), StandardCharsets.UTF_8);
    }

    /**
     * URL-safe encoding without padding, as used in tokens.
     *
     * @param bytes raw bytes
     * @return the URL-safe Base64 text
     */
    public static String urlSafeNoPadding(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /**
     * MIME encoding inserts CRLF every 76 characters.
     *
     * @param size how many bytes to encode
     * @return the number of lines the MIME output has
     */
    public static int mimeLineCount(int size) {
        byte[] data = new byte[size];
        for (int i = 0; i < size; i++) {
            data[i] = (byte) i;
        }
        String mime = Base64.getMimeEncoder().encodeToString(data);
        return mime.split("\r\n").length;
    }

    /**
     * Shows why the URL alphabet exists: bytes 0xFB 0xFF encode to '+' and '/' in the basic alphabet.
     *
     * @return basic vs URL-safe encoding of the same bytes
     */
    public static String basicVersusUrl() {
        byte[] bytes = {(byte) 0xFB, (byte) 0xFF, (byte) 0xBF};
        return "basic=" + Base64.getEncoder().encodeToString(bytes) + ", url=" + Base64.getUrlEncoder().encodeToString(bytes);
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("== java.util.Base64 (JEP 135, Standard in Java 8) ==");
        String encoded = encode("Java 8 ☕");
        out.println("encode(\"Java 8 ☕\") = " + encoded);
        out.println("decode back = " + decode(encoded));
        out.println("padding: a -> " + encode("a") + ", ab -> " + encode("ab") + ", abc -> " + encode("abc"));
        out.println(basicVersusUrl());
        out.println("url-safe without padding of {1,2,3,4} = " + urlSafeNoPadding(new byte[] {1, 2, 3, 4}));
        out.println("MIME lines for 100 bytes = " + mimeLineCount(100));
        try {
            decode("not*base64");
        } catch (IllegalArgumentException e) {
            out.println("invalid input -> IllegalArgumentException");
        }
        // The MIME decoder skips characters outside the alphabet, such as line breaks.
        out.println("MIME decoder ignores junk: "
                + new String(Base64.getMimeDecoder().decode("SmF2\r\nYQ=="), StandardCharsets.UTF_8));
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
