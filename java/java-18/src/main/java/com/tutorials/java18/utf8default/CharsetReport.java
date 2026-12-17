package com.tutorials.java18.utf8default;

import java.nio.charset.Charset;

/**
 * Prints the charset settings of the running JVM, one per line: the default charset, then
 * {@code native.encoding}, then {@code file.encoding}.
 *
 * <p>Start it with different {@code -Dfile.encoding=...} values to see JEP 400 at work:
 * nothing or {@code UTF-8} gives UTF-8; {@code COMPAT} gives the pre-Java-18 default, which is
 * whatever {@code native.encoding} says. The regression tests do exactly that.
 *
 * @author Animesh Kumar Dubey
 */
public final class CharsetReport {

    private CharsetReport() {
    }

    /** Prints the three values; only ASCII is printed, so the console encoding does not matter. */
    public static void main(String[] args) {
        System.out.println(Charset.defaultCharset().name());
        System.out.println(System.getProperty("native.encoding"));
        System.out.println(System.getProperty("file.encoding"));
    }
}
