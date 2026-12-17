package com.tutorials.java19.unicodeandconsole;

/**
 * Prints the value of {@code stdout.encoding} through {@code System.out} itself.
 *
 * <p>Run it with {@code -Dstdout.encoding=UTF-16BE} and look at the raw bytes: each ASCII
 * character comes out as two bytes, proving that the property (new in Java 19) controls how
 * {@code System.out} encodes text. The regression tests do exactly that.
 *
 * @author Animesh Kumar Dubey
 */
public final class StdoutEncodingProbe {

    private StdoutEncodingProbe() {
    }

    /** Prints the property value and System.out's charset. */
    public static void main(String[] args) {
        System.out.println(System.getProperty("stdout.encoding") + " " + System.out.charset());
    }
}
