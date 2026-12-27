package com.tutorials.java17.deserializationfilters;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InvalidClassException;
import java.io.ObjectInputFilter;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.PrintStream;
import java.io.Serializable;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;

/**
 * Context-specific deserialization filters (JEP 415, STANDARD in Java 17).
 *
 * <p>Deserializing untrusted bytes is dangerous: the stream decides which classes get instantiated,
 * and "gadget chains" of ordinary library classes have led to remote code execution. Java 9
 * (JEP 290) added {@link ObjectInputFilter}: a filter sees each class (and array sizes, depth, ...)
 * before it is created and answers ALLOWED, REJECTED or UNDECIDED. But there was only ONE JVM-wide
 * filter plus optional per-stream filters, and a library could not know which filter applied.
 *
 * <p>Java 17 adds:
 * <ul>
 *   <li>a JVM-wide <b>filter factory</b> ({@code ObjectInputFilter.Config.setSerialFilterFactory}
 *       or {@code -Djdk.serialFilterFactory=Class}): a {@code BinaryOperator<ObjectInputFilter>}
 *       called for EVERY new {@code ObjectInputStream} (and whenever a stream filter is set) to
 *       decide the effective filter for that stream, so the filter can depend on the context
 *       (which library, which thread, which request);</li>
 *   <li>filter building blocks: {@code ObjectInputFilter.allowFilter(predicate, otherStatus)},
 *       {@code rejectFilter(predicate, otherStatus)}, {@code merge(filter, another)} and
 *       {@code rejectUndecidedClass(filter)}.</li>
 * </ul>
 * The factory can be set only once per JVM, before the first stream is created, so this lesson
 * shows the factory's logic in-process and installs a real factory only in a child JVM
 * ({@link FilterFactoryMain}, run by the tests).
 *
 * @author Animesh Kumar Dubey
 */
public final class DeserializationFiltersExample {

    private DeserializationFiltersExample() {
    }

    /** An application class that is safe to deserialize. */
    public static final class Note implements Serializable {
        private static final long serialVersionUID = 1L;
        /** The note text. */
        public final String text;

        /**
         * Creates a note.
         *
         * @param text the text
         */
        public Note(String text) {
            this.text = text;
        }
    }

    /**
     * Filter that allows exactly our package plus a few safe JDK classes, and REJECTS every other
     * class. For non-class checks (depth, array length, ...) the result stays UNDECIDED.
     *
     * @return the allow-list filter
     */
    public static ObjectInputFilter allowListFilter() {
        // allowFilter(predicate, otherStatus): ALLOWED when the predicate is true for the class,
        // otherStatus when false, UNDECIDED when there is no class (e.g. a pure limit check).
        return ObjectInputFilter.allowFilter(DeserializationFiltersExample::isAllowedClass,
                ObjectInputFilter.Status.REJECTED);
    }

    /**
     * The allow-list as a predicate.
     *
     * @param type a class from the stream
     * @return true for our package, String, and primitive arrays
     */
    static boolean isAllowedClass(Class<?> type) {
        return type.getPackageName().equals(DeserializationFiltersExample.class.getPackageName())
                || type == String.class
                || (type.isArray() && type.getComponentType().isPrimitive());
    }

    /**
     * A limits filter written the "Java 9 way", from a pattern string.
     *
     * @return a filter that rejects graphs deeper than 5 or arrays longer than 1000
     */
    public static ObjectInputFilter limits() {
        return ObjectInputFilter.Config.createFilter("maxdepth=5;maxarray=1000");
    }

    /**
     * The factory function that a JVM-wide filter factory would use: combine our allow-list with the
     * filter in force so far and the newly requested one (if any), and reject any class that all of
     * them leave undecided. Dropping {@code current} here would silently lose earlier limits.
     *
     * @param current   the filter currently chosen for the stream (may be null)
     * @param requested the filter the code asked for (may be null)
     * @return the effective filter
     */
    public static ObjectInputFilter combine(ObjectInputFilter current, ObjectInputFilter requested) {
        // merge: REJECTED if either rejects, ALLOWED if either allows (and none rejects), else UNDECIDED.
        // A null second argument is fine: merge then returns the first filter alone.
        ObjectInputFilter merged = ObjectInputFilter.merge(
                ObjectInputFilter.merge(allowListFilter(), requested), current);
        // rejectUndecidedClass: a CLASS that nobody decided about is rejected instead of let through.
        return ObjectInputFilter.rejectUndecidedClass(merged);
    }

    /**
     * Serializes a value to bytes.
     *
     * @param value the value
     * @return the serialized form
     */
    public static byte[] serialize(Object value) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ObjectOutputStream out = new ObjectOutputStream(bytes)) {
            out.writeObject(value);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return bytes.toByteArray();
    }

    /**
     * Deserializes with a per-stream filter and reports the outcome.
     *
     * @param data   serialized bytes
     * @param filter the filter for this stream (null = none)
     * @return "ok: <class>" or "rejected"
     */
    public static String readWith(byte[] data, ObjectInputFilter filter) {
        try (ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(data))) {
            if (filter != null) {
                in.setObjectInputFilter(filter);
            }
            Object value = in.readObject();
            return "ok: " + value.getClass().getSimpleName();
        } catch (InvalidClassException e) {
            // A rejected class surfaces as InvalidClassException("filter status: REJECTED").
            return "rejected";
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Records which classes a filter is asked about, to show the order of checks.
     *
     * @param data serialized bytes
     * @return the classes the filter saw (simple names)
     */
    public static List<String> classesSeen(byte[] data) {
        List<String> seen = new ArrayList<>();
        ObjectInputFilter spy = info -> {
            if (info.serialClass() != null) {
                seen.add(info.serialClass().getSimpleName());
            }
            return ObjectInputFilter.Status.UNDECIDED;
        };
        readWith(data, spy);
        return seen;
    }

    /**
     * Prints a deterministic walkthrough.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Context-specific deserialization filters (JEP 415, Java 17) ==");
        byte[] note = serialize(new Note("hello"));
        byte[] date = serialize(new Date(0));
        byte[] bigArray = serialize(new int[5000]);
        out.println("no filter, Note             -> " + readWith(note, null));
        out.println("no filter, Date             -> " + readWith(date, null));
        out.println("allowListFilter, Note       -> " + readWith(note, allowListFilter()));
        out.println("allowListFilter, Date       -> " + readWith(date, allowListFilter()));
        out.println("limits(), int[5000]         -> " + readWith(bigArray, limits()));
        out.println("combine(null, limits), Note -> " + readWith(note, combine(null, limits())));
        out.println("combine(null, limits), Date -> " + readWith(date, combine(null, limits())));
        out.println("combine(null, limits), int[5000] -> " + readWith(bigArray, combine(null, limits())));
        out.println("classes checked for a Note: " + classesSeen(note));
        out.println("JVM-wide factory: see FilterFactoryMain (run in a child JVM by the integration tests)");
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
