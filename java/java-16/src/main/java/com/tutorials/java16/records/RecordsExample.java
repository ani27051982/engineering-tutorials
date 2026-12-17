package com.tutorials.java16.records;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InvalidObjectException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.PrintStream;
import java.io.Serializable;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * Records (JEP 395, STANDARD in Java 16).
 *
 * <p>A record is a transparent carrier for a fixed set of values, its <em>components</em>.
 * {@code record Point(int x, int y)} gives you, for free:
 * <ul>
 *   <li>a private final field per component and a public accessor with the same name ({@code x()});</li>
 *   <li>the <em>canonical constructor</em> {@code Point(int x, int y)};</li>
 *   <li>{@code equals}/{@code hashCode} based on all components, and {@code toString} like
 *       {@code Point[x=1, y=2]}.</li>
 * </ul>
 * A record is implicitly {@code final}, extends {@link Record}, cannot declare instance fields
 * (the components ARE the state) and cannot extend another class, but it may implement
 * interfaces and declare static members, instance methods, nested types and extra constructors
 * (which must delegate to the canonical one).
 *
 * <p>History: preview in 14 (JEP 359) and 15 (JEP 384), standard in 16. Java 16 also relaxed an old
 * rule so that <b>inner classes may declare static members</b>, which is what lets a record (an
 * implicitly static type) be declared inside an inner class.
 *
 * @author Animesh Kumar Dubey
 */
public final class RecordsExample {

    private RecordsExample() {
    }

    /**
     * Two-dimensional point: the minimal record.
     *
     * @param x horizontal coordinate
     * @param y vertical coordinate
     */
    public record Point(int x, int y) {
        /** Static fields are allowed. */
        public static final Point ORIGIN = new Point(0, 0);

        /**
         * A non-canonical constructor must delegate to the canonical one with {@code this(...)}.
         *
         * @param both value used for x and y
         */
        public Point(int both) {
            this(both, both);
        }

        /**
         * Returns a moved copy: records are immutable, so "withers" create new instances.
         *
         * @param dx change of x
         * @param dy change of y
         * @return a new point
         */
        public Point translate(int dx, int dy) {
            return new Point(x + dx, y + dy);
        }
    }

    /**
     * A compact constructor validates and normalises; the fields are assigned after its body.
     *
     * @param email   address, stored trimmed and lower-cased
     * @param display display name, defaulted to the local part of the address when blank
     */
    public record User(String email, String display) {
        /** Validation and normalisation of both components. */
        public User {
            Objects.requireNonNull(email, "email");
            email = email.trim().toLowerCase(Locale.ROOT);
            if (!email.contains("@")) {
                throw new IllegalArgumentException("not an email address: " + email);
            }
            if (display == null || display.isBlank()) {
                display = email.substring(0, email.indexOf('@'));
            }
        }
    }

    /**
     * Records can implement interfaces (here {@link Comparable}) and override generated members.
     *
     * @param name  product name
     * @param cents price in cents
     */
    public record Product(String name, long cents) implements Comparable<Product> {
        /** Sort cheapest first, then by name. */
        private static final Comparator<Product> ORDER =
                Comparator.comparingLong(Product::cents).thenComparing(Product::name);

        @Override
        public int compareTo(Product other) {
            return ORDER.compare(this, other);
        }

        /**
         * Overriding toString is allowed; equals/hashCode stay generated.
         *
         * @return e.g. {@code "tea (3.50)"}
         */
        @Override
        public String toString() {
            return String.format(Locale.ROOT, "%s (%d.%02d)", name, cents / 100, cents % 100);
        }
    }

    /**
     * A serializable record. Deserialization of a record ALWAYS goes through the canonical
     * constructor, so the validation in the compact constructor also protects against crafted
     * byte streams (unlike ordinary classes, whose fields are filled in reflectively).
     *
     * @param percent a value between 0 and 100
     */
    public record Percentage(int percent) implements Serializable {
        /** Rejects values outside 0..100. */
        public Percentage {
            if (percent < 0 || percent > 100) {
                throw new IllegalArgumentException("percent out of range: " + percent);
            }
        }
    }

    /**
     * An INNER (non-static) class that declares a record and a static field. Both were compile
     * errors before Java 16; JEP 395 lifted the restriction.
     */
    public final class Inventory {
        /** Static member in an inner class: legal since Java 16. */
        static final String UNIT = "pcs";

        /**
         * A record nested in an inner class (records are implicitly static).
         *
         * @param sku   stock keeping unit
         * @param count how many
         */
        record Stock(String sku, int count) {
        }

        /**
         * Formats a stock line.
         *
         * @param sku   stock keeping unit
         * @param count how many
         * @return e.g. {@code "A-1: 3 pcs"}
         */
        public String line(String sku, int count) {
            Stock stock = new Stock(sku, count);
            return stock.sku() + ": " + stock.count() + " " + UNIT;
        }
    }

    /**
     * Creates an {@link Inventory} (an inner class needs an enclosing instance) and formats a line.
     *
     * @param sku   stock keeping unit
     * @param count how many
     * @return the formatted stock line
     */
    public static String inventoryLine(String sku, int count) {
        return new RecordsExample().new Inventory().line(sku, count);
    }

    /**
     * Groups words by first letter using a LOCAL record as a readable intermediate value.
     *
     * @param words some words
     * @return first letter mapped to the words starting with it, both sorted
     */
    public static Map<Character, List<String>> byInitial(List<String> words) {
        // Local records are implicitly static: they cannot use the method's local variables.
        record Tagged(char initial, String word) {
        }
        return words.stream()
                .filter(w -> !w.isEmpty())
                .map(w -> new Tagged(Character.toLowerCase(w.charAt(0)), w))
                .sorted(Comparator.comparing(Tagged::word))
                .collect(Collectors.groupingBy(Tagged::initial, TreeMap::new,
                        Collectors.mapping(Tagged::word, Collectors.toList())));
    }

    /**
     * Describes the components of a record class through reflection ({@link Class#isRecord()},
     * {@link Class#getRecordComponents()}, both standard since 16).
     *
     * @param type any class
     * @return "name:Type" per component
     * @throws IllegalArgumentException if {@code type} is not a record
     */
    public static List<String> components(Class<?> type) {
        if (!type.isRecord()) {
            throw new IllegalArgumentException(type.getSimpleName() + " is not a record");
        }
        List<String> result = new ArrayList<>();
        for (RecordComponent c : type.getRecordComponents()) {
            result.add(c.getName() + ":" + c.getType().getSimpleName());
        }
        return result;
    }

    /**
     * Serializes and deserializes an object in memory.
     *
     * @param value a serializable value
     * @param <T>   its type
     * @return the copy read back from the bytes
     * @throws IOException            on a stream error (including a rejected record)
     * @throws ClassNotFoundException if the class cannot be resolved
     */
    @SuppressWarnings("unchecked")
    public static <T extends Serializable> T roundTrip(T value) throws IOException, ClassNotFoundException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ObjectOutputStream out = new ObjectOutputStream(bytes)) {
            out.writeObject(value);
        }
        try (ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
            return (T) in.readObject();
        }
    }

    /**
     * Shows that a tampered stream cannot bypass the compact constructor: the serialized form of
     * {@code Percentage(50)} is patched to 200 and deserialization fails.
     *
     * @return the exception type thrown while reading the tampered bytes
     * @throws IOException on unexpected stream errors
     */
    public static String readTamperedPercentage() throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ObjectOutputStream out = new ObjectOutputStream(bytes)) {
            out.writeObject(new Percentage(50));
        }
        byte[] data = bytes.toByteArray();
        // The int component is written as the last 4 bytes (big-endian): 50 = 0x00000032.
        data[data.length - 1] = (byte) 200;
        try (ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(data))) {
            in.readObject();
            return "no exception";
        } catch (InvalidObjectException e) {
            // The canonical constructor threw; serialization wraps it as InvalidObjectException.
            return e.getClass().getSimpleName() + " caused by " + e.getCause().getClass().getSimpleName();
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Prints a deterministic walkthrough.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Records (JEP 395, standard in Java 16) ==");
        Point p = new Point(2, 3);
        out.println("new Point(2, 3)              = " + p);
        out.println("new Point(7) (delegating)    = " + new Point(7));
        out.println("p.translate(1, -1)           = " + p.translate(1, -1));
        out.println("p.equals(new Point(2, 3))    = " + p.equals(new Point(2, 3)));
        out.println("Point.ORIGIN                 = " + Point.ORIGIN);
        out.println("new User(\" Ana@Example.COM \", \"\") = " + new User(" Ana@Example.COM ", ""));
        try {
            new User("nobody", "x");
        } catch (IllegalArgumentException e) {
            out.println("new User(\"nobody\", \"x\")      -> " + e.getMessage());
        }
        List<Product> products = new ArrayList<>(List.of(new Product("tea", 350), new Product("cake", 425),
                new Product("bun", 350)));
        products.sort(null);
        out.println("sorted products              = " + products);
        out.println("RecordsExample.Inventory     = " + inventoryLine("A-1", 3));
        out.println("byInitial                    = " + byInitial(List.of("pear", "apple", "plum", "avocado")));
        out.println("components(User)             = " + components(User.class));
        try {
            out.println("serialization round trip     = " + roundTrip(new Percentage(42)));
            out.println("tampered stream (200%)       -> " + readTamperedPercentage());
        } catch (IOException | ClassNotFoundException e) {
            throw new IllegalStateException(e);
        }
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
