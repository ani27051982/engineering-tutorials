package com.tutorials.java17.sealedclasses;

import java.io.PrintStream;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

/**
 * Sealed classes and interfaces (JEP 409, STANDARD in Java 17).
 *
 * <p>A {@code sealed} class or interface names the only classes allowed to extend or implement it:
 * <pre>{@code
 * public sealed interface Shape permits Circle, Square, Rectangle { }
 * }</pre>
 * Every permitted subclass must declare how the hierarchy continues: {@code final} (stop),
 * {@code sealed} (continue, but closed again) or {@code non-sealed} (open for anybody). Records are
 * implicitly final, which makes them the natural leaves of a sealed hierarchy ("algebraic data
 * types": a Shape IS a Circle OR a Square OR a Rectangle).
 *
 * <p>Why it matters: the set of subtypes becomes part of the API. Readers and tools know all cases;
 * the compiler can check that a pattern {@code switch} handles every case without a {@code default}
 * (preview in 17, see {@code patternswitch}; standard in 21); and library authors can expose an
 * abstract type without letting clients add implementations that break invariants.
 *
 * <p>Rules worth remembering: the permitted subclasses must be in the same module (or, in the
 * unnamed module, the same package) as the sealed class; if they are all in the same source file the
 * {@code permits} clause may be omitted; {@code sealed}/{@code permits}/{@code non-sealed} are
 * contextual keywords. History: preview in 15 (JEP 360) and 16 (JEP 397), final in 17.
 *
 * @author Animesh Kumar Dubey
 */
public final class SealedClassesExample {

    private SealedClassesExample() {
    }

    /** Closed set of shapes; the leaves are records. */
    public sealed interface Shape permits Circle, Square, Rectangle {
    }

    /**
     * A circle (records are implicitly final, so no modifier is needed).
     *
     * @param radius radius
     */
    public record Circle(double radius) implements Shape {
    }

    /**
     * A square.
     *
     * @param side side length
     */
    public record Square(double side) implements Shape {
    }

    /**
     * A rectangle.
     *
     * @param width  width
     * @param height height
     */
    public record Rectangle(double width, double height) implements Shape {
    }

    /** A sealed class hierarchy with all three kinds of permitted subclasses. */
    public abstract static sealed class Account permits Checking, Savings, Investment {
        private final String id;

        /**
         * Creates an account.
         *
         * @param id account id
         */
        protected Account(String id) {
            this.id = id;
        }

        /**
         * The account id.
         *
         * @return the id
         */
        public String id() {
            return id;
        }
    }

    /** {@code final}: no subclasses. */
    public static final class Checking extends Account {
        /**
         * Creates a checking account.
         *
         * @param id account id
         */
        public Checking(String id) {
            super(id);
        }
    }

    /** {@code sealed}: only {@link YouthSavings} may extend it. */
    public static sealed class Savings extends Account permits YouthSavings {
        /**
         * Creates a savings account.
         *
         * @param id account id
         */
        public Savings(String id) {
            super(id);
        }
    }

    /** The only subclass of {@link Savings}. */
    public static final class YouthSavings extends Savings {
        /**
         * Creates a youth savings account.
         *
         * @param id account id
         */
        public YouthSavings(String id) {
            super(id);
        }
    }

    /** {@code non-sealed}: partners may add their own investment products. */
    public static non-sealed class Investment extends Account {
        /**
         * Creates an investment account.
         *
         * @param id account id
         */
        public Investment(String id) {
            super(id);
        }
    }

    /** A partner product: legal without being listed, because {@link Investment} is non-sealed. */
    public static class CryptoFund extends Investment {
        /**
         * Creates a fund account.
         *
         * @param id account id
         */
        public CryptoFund(String id) {
            super(id);
        }
    }

    /**
     * Computes the area with {@code instanceof} patterns. Without a pattern {@code switch} (preview
     * in 17) the compiler cannot prove completeness, so an exception guards the impossible case.
     *
     * @param shape any shape
     * @return the area
     */
    public static double area(Shape shape) {
        if (shape instanceof Circle c) {
            return Math.PI * c.radius() * c.radius();
        } else if (shape instanceof Square s) {
            return s.side() * s.side();
        } else if (shape instanceof Rectangle r) {
            return r.width() * r.height();
        }
        throw new IllegalStateException("unreachable: Shape is sealed");
    }

    /**
     * Describes the hierarchy of a sealed type, recursively, using the reflection API
     * ({@link Class#isSealed()}, {@link Class#getPermittedSubclasses()}).
     *
     * @param type a class or interface
     * @return e.g. {@code "Account{Checking, Savings{YouthSavings}, Investment(non-sealed)}"}
     */
    public static String hierarchy(Class<?> type) {
        if (type.isSealed()) {
            return type.getSimpleName() + Arrays.stream(type.getPermittedSubclasses())
                    .map(SealedClassesExample::hierarchy)
                    .collect(Collectors.joining(", ", "{", "}"));
        }
        // Not sealed: either final (records, final classes) or open again (non-sealed).
        boolean isFinal = java.lang.reflect.Modifier.isFinal(type.getModifiers());
        return type.getSimpleName() + (isFinal ? "" : "(non-sealed)");
    }

    /**
     * Prints a deterministic walkthrough.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Sealed classes (JEP 409, standard in Java 17) ==");
        for (Shape shape : List.of(new Circle(1), new Square(2), new Rectangle(2, 3))) {
            out.println(shape + " area = " + String.format(Locale.ROOT, "%.2f", area(shape)));
        }
        out.println("hierarchy(Shape)   = " + hierarchy(Shape.class));
        out.println("hierarchy(Account) = " + hierarchy(Account.class));
        out.println("CryptoFund is an Account: " + (new CryptoFund("c-1") instanceof Account));
        out.println("Shape.class.isSealed() = " + Shape.class.isSealed()
                + ", Circle.class.isSealed() = " + Circle.class.isSealed());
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
