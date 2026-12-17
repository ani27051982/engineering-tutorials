/*
 * Helper for the packaged JEP 458 sample.
 * Author: Animesh Kumar Dubey
 */
package com.example.util;

/**
 * Text helpers used by App from another package of the same source tree.
 *
 * @author Animesh Kumar Dubey
 */
public final class Text {

    private Text() {
    }

    /** Frames the text: "== text ==". */
    public static String banner(String text) {
        return "== " + text + " ==";
    }
}
