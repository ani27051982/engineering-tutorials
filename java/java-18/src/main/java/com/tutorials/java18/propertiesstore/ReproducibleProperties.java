package com.tutorials.java18.propertiesstore;

import java.io.IOException;
import java.io.PrintStream;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.util.Properties;

/**
 * Java 18 (Standard, behaviour + system property): {@link Properties#store} output is reproducible.
 *
 * <p>{@code Properties} is a hash table, so before Java 18 {@code store(...)} wrote the keys in
 * hash order, and it always wrote the current date as a {@code #} comment. Two builds of the
 * same project therefore produced different .properties files (bad for reproducible builds,
 * caching and diffs). Java 18 changed two things:
 * <ul>
 *   <li>keys are written in their natural (sorted) order;</li>
 *   <li>the system property {@code java.properties.date} replaces the date comment, so a build
 *       can pin it (for example to the commit time, or to a fixed value).</li>
 * </ul>
 * {@code Properties.load} ignores comments, so readers see no difference.
 *
 * @author Animesh Kumar Dubey
 */
public final class ReproducibleProperties {

    /** System property read by {@code Properties.store} since Java 18. */
    public static final String DATE_PROPERTY = "java.properties.date";

    private ReproducibleProperties() {
    }

    /** Builds properties whose insertion order is deliberately not alphabetical. */
    public static Properties sample() {
        Properties props = new Properties();
        props.setProperty("server.port", "8080");
        props.setProperty("app.name", "tutorial");
        props.setProperty("db.url", "jdbc:h2:mem:test");
        props.setProperty("cache.size", "128");
        return props;
    }

    /** {@code store} into a String (the first line after the header comment is the date comment). */
    public static String store(Properties props, String header) {
        StringWriter writer = new StringWriter();
        try {
            props.store(writer, header);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return writer.toString().replace("\r\n", "\n");
    }

    /**
     * The date comment line of a stored file (the second line when a header is given).
     * {@code java.properties.date} is read when the JVM starts, so pin it on the command line:
     * {@code java -Djava.properties.date="build 42" ...}.
     */
    public static String dateComment(String stored) {
        return stored.lines().skip(1).findFirst().orElse("");
    }

    /** The stored text without its date comment line, i.e. the part that is always reproducible. */
    public static String withoutDateComment(String stored) {
        String date = dateComment(stored);
        return stored.replaceFirst(java.util.regex.Pattern.quote(date + "\n"), "");
    }

    /** Prints the walkthrough (the date line only when it was pinned, so the output is stable). */
    public static void demo(PrintStream out) {
        out.println("[STANDARD in Java 18, API behaviour] Properties.store: sorted keys + java.properties.date");
        String stored = store(sample(), "tutorial settings");
        out.print(withoutDateComment(stored));
        if (System.getProperty(DATE_PROPERTY) == null) {
            out.println("(date comment = the current date; start the JVM with -D" + DATE_PROPERTY + "=... to pin it)");
        } else {
            out.println("date comment pinned by -D" + DATE_PROPERTY + ": " + dateComment(stored));
        }
        out.println("keys are sorted although inserted as server.port, app.name, db.url, cache.size");
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
