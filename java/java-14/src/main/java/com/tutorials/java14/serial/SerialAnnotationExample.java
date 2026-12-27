package com.tutorials.java14.serial;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InvalidObjectException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.ObjectStreamClass;
import java.io.PrintStream;
import java.io.Serial;
import java.io.Serializable;
import java.io.UncheckedIOException;
import java.util.Locale;

/**
 * The {@code java.io.Serial} annotation (new in Java 14).
 *
 * <p>Java serialization looks for a handful of "magic" members by NAME and SIGNATURE:
 * {@code serialVersionUID}, {@code serialPersistentFields}, {@code writeObject},
 * {@code readObject}, {@code readObjectNoData}, {@code writeReplace} and {@code readResolve}.
 * They are private and never called by your code, so a typo (say {@code readObjet}) or a wrong
 * signature silently turns them into ordinary unused methods, and serialization quietly behaves
 * differently. {@code @Serial} marks a member as "this is meant to be part of the serialization
 * mechanism". It documents intent for readers, and it lets tools check the declaration: later
 * javac versions report misplaced or misspelled {@code @Serial} members under {@code -Xlint:serial}.
 *
 * <p>The annotation has {@code @Retention(SOURCE)}: it changes nothing at run time. This example
 * therefore shows a correct serializable class whose magic members carry {@code @Serial}, and the
 * demo proves that serialization uses them (custom field encoding, validation in readObject,
 * a canonical instance via readResolve).
 *
 * <p>Status: Standard (new API in Java 14).
 *
 * @author Animesh Kumar Dubey
 */
public final class SerialAnnotationExample {

    private SerialAnnotationExample() {
    }

    /**
     * A money amount that serializes its value in cents and validates it when read back.
     *
     * @author Animesh Kumar Dubey
     */
    public static final class Money implements Serializable {

        /** Version of the serialized form; @Serial says "serialization reads this field". */
        @Serial
        private static final long serialVersionUID = 1L;

        /** The amount in cents; transient because writeObject writes it in its own format. */
        private transient long cents;

        /** Currency code, written by the default mechanism. */
        private final String currency;

        /** Creates an amount; negative amounts are not allowed. */
        public Money(long cents, String currency) {
            if (cents < 0) {
                throw new IllegalArgumentException("negative amount");
            }
            this.cents = cents;
            this.currency = currency;
        }

        /** The amount in cents. */
        public long cents() {
            return cents;
        }

        /** The currency code. */
        public String currency() {
            return currency;
        }

        /** Writes the default fields, then the amount as a String (a custom encoding). */
        @Serial
        private void writeObject(ObjectOutputStream out) throws IOException {
            out.defaultWriteObject();
            out.writeUTF(Long.toString(cents));
        }

        /** Reads the custom encoding back and re-checks the invariant the constructor enforces. */
        @Serial
        private void readObject(ObjectInputStream in) throws IOException, ClassNotFoundException {
            in.defaultReadObject();
            cents = Long.parseLong(in.readUTF());
            if (cents < 0) {
                // Deserialization bypasses constructors, so validation must be repeated here.
                throw new InvalidObjectException("negative amount in stream");
            }
        }

        @Override
        public String toString() {
            return cents / 100 + "." + String.format(Locale.ROOT, "%02d", cents % 100) + " " + currency;
        }
    }

    /**
     * A singleton that stays a singleton after deserialization thanks to readResolve.
     *
     * @author Animesh Kumar Dubey
     */
    public static final class NoDiscount implements Serializable {

        @Serial
        private static final long serialVersionUID = 1L;

        /** The one instance. */
        public static final NoDiscount INSTANCE = new NoDiscount();

        private NoDiscount() {
        }

        /** Replaces the freshly deserialized copy with the canonical instance. */
        @Serial
        private Object readResolve() {
            return INSTANCE;
        }
    }

    /** Serializes an object to bytes. */
    public static byte[] serialize(Serializable value) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ObjectOutputStream out = new ObjectOutputStream(bytes)) {
            out.writeObject(value);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return bytes.toByteArray();
    }

    /**
     * Reads an object back from bytes.
     *
     * @throws IOException when the stream is corrupt or a readObject check fails
     */
    public static Object deserialize(byte[] data) throws IOException {
        try (ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(data))) {
            return in.readObject();
        } catch (ClassNotFoundException e) {
            throw new IOException(e);
        }
    }

    /** Round trip helper used by the demo and the tests. */
    public static Object roundTrip(Serializable value) {
        try {
            return deserialize(serialize(value));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The serialVersionUID that the serialization machinery actually uses for a class. */
    public static long serialVersionUidOf(Class<?> type) {
        return ObjectStreamClass.lookup(type).getSerialVersionUID();
    }

    /** Prints the walkthrough; deterministic, so the regression suite can compare it with a golden file. */
    public static void demo(PrintStream out) {
        out.println("[STANDARD in Java 14] @java.io.Serial marks the members serialization uses");
        Money price = new Money(1999, "EUR");
        Money copy = (Money) roundTrip(price);
        out.println("Money " + price + " -> round trip -> " + copy + " (custom writeObject/readObject)");
        out.println("serialVersionUID used: " + serialVersionUidOf(Money.class));
        out.println("readResolve keeps the singleton: " + (roundTrip(NoDiscount.INSTANCE) == NoDiscount.INSTANCE));
        out.println("@Serial retention: " + Serial.class.getAnnotation(java.lang.annotation.Retention.class).value()
                + " (no run-time effect, it is for readers and compilers)");
    }

    /** Runs the demo on the console. */
    public static void main(String[] args) {
        demo(System.out);
    }
}
