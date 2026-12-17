package com.tutorials.java9.resourcebundles;

import java.io.PrintStream;
import java.util.Locale;
import java.util.ResourceBundle;

/**
 * UTF-8 property resource bundles (JEP 226, Standard in Java 9).
 *
 * <p>Up to Java 8, {@code PropertyResourceBundle} read {@code .properties} files as ISO-8859-1, so
 * every non-Latin-1 character had to be written as a {@code \u00fc}-style escape (usually with the
 * {@code native2ascii} tool). Java 9 reads them as UTF-8, falling back to ISO-8859-1 only when the
 * file is not valid UTF-8, so translators can edit {@code messages_de.properties} with
 * "Grüß Gott" directly. ({@code Properties.load(InputStream)} itself still uses ISO-8859-1; this
 * change is about resource bundles.)
 *
 * <p>The bundles live in {@code src/main/resources/com/tutorials/java9/resourcebundles/}. The
 * lookups use {@link ResourceBundle.Control#getNoFallbackControl} so the result does not depend on
 * the machine's default locale.
 *
 * @author Animesh Kumar Dubey
 */
public final class Utf8ResourceBundleExample {

    /** Base name of the bundle family. */
    public static final String BUNDLE = "com.tutorials.java9.resourcebundles.messages";

    private Utf8ResourceBundleExample() {
    }

    /**
     * Looks up a message for a locale, ignoring the default locale.
     *
     * @param locale the locale
     * @param key the message key
     * @return the message
     */
    public static String message(Locale locale, String key) {
        ResourceBundle rb = ResourceBundle.getBundle(BUNDLE, locale,
                ResourceBundle.Control.getNoFallbackControl(ResourceBundle.Control.FORMAT_PROPERTIES));
        return rb.getString(key);
    }

    /**
     * Code points of a message, to prove the characters were decoded, not mangled.
     *
     * @param locale the locale
     * @param key the key
     * @return the code points as U+XXXX
     */
    public static String codePoints(Locale locale, String key) {
        StringBuilder sb = new StringBuilder();
        message(locale, key).codePoints().forEach(cp -> sb.append(String.format("U+%04X ", cp)));
        return sb.toString().trim();
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("== UTF-8 property resource bundles (JEP 226, Standard in Java 9) ==");
        out.println("root greeting: " + message(Locale.ROOT, "greeting"));
        out.println("de greeting: " + message(Locale.GERMAN, "greeting") + " [" + codePoints(Locale.GERMAN, "greeting") + "]");
        out.println("de currency: " + message(Locale.GERMAN, "currency"));
        out.println("ja greeting: " + message(Locale.JAPANESE, "greeting"));
        out.println("ja currency (falls back to the base bundle): " + message(Locale.JAPANESE, "currency"));
        out.println("fr greeting (no fr bundle, base bundle used): " + message(Locale.FRENCH, "greeting"));
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
