package com.tutorials.java9.serialfilter;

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
import java.util.List;

/**
 * Filter incoming serialization data (JEP 290, Standard in Java 9; also back-ported to 8u121).
 *
 * <p><strong>Problem solved:</strong> Java deserialization instantiates whatever classes the byte
 * stream names, which made "deserialization gadget chains" a top remote-code-execution risk.
 * An {@link ObjectInputFilter} inspects each class, array length, nesting depth, reference count
 * and byte count <em>before</em> the object is created, and can reject the stream.
 *
 * <ul>
 *   <li>Pattern filters: {@code ObjectInputFilter.Config.createFilter("com.shop.*;java.base/*;!*")}
 *       (allow-list, then reject everything else), plus limits like {@code maxdepth=5}.</li>
 *   <li>Per-stream: {@code ois.setObjectInputFilter(filter)}.</li>
 *   <li>Process-wide: the {@code jdk.serialFilter} system/security property, or
 *       {@code Config.setSerialFilter}.</li>
 * </ul>
 * A rejected stream fails with {@link InvalidClassException} ("filter status: REJECTED").
 * Best practice remains: do not deserialize untrusted data at all; when you must, allow-list.
 *
 * @author Animesh Kumar Dubey
 */
public final class SerializationFilterExample {

    private SerializationFilterExample() {
    }

    /** A class our application expects to receive. */
    public static final class Order implements Serializable {
        private static final long serialVersionUID = 1L;
        /** Product code. */
        public final String sku;

        /**
         * Creates an order.
         *
         * @param sku product code
         */
        public Order(String sku) {
            this.sku = sku;
        }
    }

    /** A class an attacker might smuggle in (here harmless, but not on our allow-list). */
    public static final class Gadget implements Serializable {
        private static final long serialVersionUID = 1L;
    }

    /** Only our Order class and java.base types; reject everything else. */
    public static final String ALLOW_LIST = Order.class.getName() + ";java.base/*;!*";

    /**
     * Serializes an object to bytes.
     *
     * @param o the object
     * @return the serialized bytes
     */
    public static byte[] serialize(Object o) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ObjectOutputStream out = new ObjectOutputStream(bytes)) {
            out.writeObject(o);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return bytes.toByteArray();
    }

    /**
     * Deserializes with a pattern filter.
     *
     * @param data serialized bytes
     * @param pattern filter pattern for ObjectInputFilter.Config.createFilter
     * @return a description of the result: the class read, or the rejection
     */
    public static String deserialize(byte[] data, String pattern) {
        try (ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(data))) {
            in.setObjectInputFilter(ObjectInputFilter.Config.createFilter(pattern));
            Object o = in.readObject();
            return "accepted " + o.getClass().getSimpleName();
        } catch (InvalidClassException e) {
            return "rejected (InvalidClassException)";
        } catch (IOException | ClassNotFoundException e) {
            return "failed: " + e.getClass().getSimpleName();
        }
    }

    /**
     * A custom filter written as a lambda that logs what it is asked about.
     *
     * @param data serialized bytes
     * @param log receives one line per class checked
     * @return the result description
     */
    public static String deserializeWithLoggingFilter(byte[] data, List<String> log) {
        ObjectInputFilter filter = info -> {
            Class<?> c = info.serialClass();
            if (c != null) {
                log.add("check " + c.getSimpleName() + " depth=" + info.depth());
                return c == Order.class || c == String.class
                        ? ObjectInputFilter.Status.ALLOWED : ObjectInputFilter.Status.REJECTED;
            }
            return ObjectInputFilter.Status.UNDECIDED; // limits only (no class): let other checks decide
        };
        try (ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(data))) {
            in.setObjectInputFilter(filter);
            return "accepted " + in.readObject().getClass().getSimpleName();
        } catch (InvalidClassException e) {
            return "rejected (InvalidClassException)";
        } catch (IOException | ClassNotFoundException e) {
            return "failed: " + e.getClass().getSimpleName();
        }
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("== Serialization filters (JEP 290, Standard in Java 9) ==");
        out.println("allow-list: <Order>;java.base/*;!*");
        out.println("Order  -> " + deserialize(serialize(new Order("pen")), ALLOW_LIST));
        out.println("Gadget -> " + deserialize(serialize(new Gadget()), ALLOW_LIST));
        out.println("array of 1000 ints with maxarray=100 -> " + deserialize(serialize(new int[1000]), "maxarray=100"));
        List<String> log = new ArrayList<>();
        out.println("lambda filter on Order -> " + deserializeWithLoggingFilter(serialize(new Order("ink")), log) + " " + log);
        List<String> log2 = new ArrayList<>();
        out.println("lambda filter on Gadget -> " + deserializeWithLoggingFilter(serialize(new Gadget()), log2) + " " + log2);
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
