package com.tutorials.java23.preview.flexibleconstructors;

import java.io.PrintStream;
import java.io.Serial;
import java.math.BigInteger;

/**
 * Flexible constructor bodies (JEP 482, <strong>second PREVIEW in Java 23</strong>; first previewed
 * in Java 22 as "statements before super(...)", JEP 447; final in Java 25).
 *
 * <p>Before, the first statement of a constructor had to be {@code super(...)} or
 * {@code this(...)}. That forced awkward code: argument validation in a static helper, arguments
 * computed twice, and no way to run checks before the (possibly expensive) superclass constructor.
 * Now a constructor body has two parts:
 * <ul>
 *   <li>the <b>prologue</b>, before the explicit constructor call: may declare locals, validate,
 *       compute, throw, and (new in this second preview) <b>assign fields of this class</b>, but
 *       may not read fields, call instance methods or pass {@code this} anywhere (the object is
 *       not initialised yet);</li>
 *   <li>the <b>epilogue</b>, after it: the old, unrestricted constructor code.</li>
 * </ul>
 * Assigning fields in the prologue fixes a long-standing trap: a superclass constructor that calls
 * an overridable method sees the subclass fields still at their defaults ({@code null}, 0). If the
 * subclass assigns its field <em>before</em> {@code super()}, the override sees the real value.
 * {@link #describeOld(String)} and {@link #describeNew(String)} show the difference.
 *
 * @author Animesh Kumar Dubey
 */
public final class FlexibleConstructorsExample {

    /** Marker printed by the demo. */
    public static final String STATUS = "[PREVIEW in Java 23 (second preview), JEP 482]";

    private FlexibleConstructorsExample() {
    }

    /** A BigInteger that is always positive, validated before BigInteger's constructor runs. */
    public static final class PositiveBigInteger extends BigInteger {

        @Serial
        private static final long serialVersionUID = 1L;

        /**
         * Creates the number after checking it.
         *
         * @param value must be greater than zero
         * @throws IllegalArgumentException for zero or negative values
         */
        public PositiveBigInteger(long value) {
            if (value <= 0) {                                    // prologue: fail fast
                throw new IllegalArgumentException("not positive: " + value);
            }
            super(Long.toString(value));                         // parse only valid input
        }
    }

    /**
     * A superclass whose constructor calls an overridable method: a well-known anti-pattern, but
     * common in frameworks (template-method style initialisation).
     */
    public abstract static class Widget {

        /** Computed once in the constructor from the subclass's {@link #label()}. */
        private final String title;

        /**
         * Builds the title by calling the overridable method. javac's {@code this-escape} lint
         * rightly flags this: the subclass part of the object is not initialised yet. It is
         * suppressed here because showing that trap is the point of the example.
         */
        @SuppressWarnings("this-escape")
        protected Widget() {
            this.title = "[" + label() + "]";
        }

        /**
         * The label, supplied by subclasses.
         *
         * @return the label
         */
        protected abstract String label();

        /**
         * The title built in the constructor.
         *
         * @return the title
         */
        public String title() {
            return title;
        }
    }

    /** Old style: the field is assigned after super(), so Widget's constructor sees null. */
    public static final class OldButton extends Widget {

        private final String text;

        /**
         * Assigns the field the only way Java 22 allowed: after the super call.
         *
         * @param text the button text
         */
        public OldButton(String text) {
            super();                 // Widget() calls label() now: text is still null here
            this.text = text;
        }

        @Override
        protected String label() {
            return "button " + text;
        }
    }

    /** New style: the field is assigned in the prologue, so Widget's constructor sees it. */
    public static final class NewButton extends Widget {

        private final String text;

        /**
         * Assigns the field before the super call (allowed since this second preview).
         *
         * @param text the button text
         */
        public NewButton(String text) {
            this.text = text;        // prologue: assigning is allowed, reading this.text is not
            super();                 // Widget() calls label(): text is already set
        }

        @Override
        protected String label() {
            return "button " + text;
        }
    }

    /**
     * Title of an {@link OldButton}.
     *
     * @param text button text
     * @return "[button null]": the trap
     */
    public static String describeOld(String text) {
        return new OldButton(text).title();
    }

    /**
     * Title of a {@link NewButton}.
     *
     * @param text button text
     * @return "[button text]": fixed
     */
    public static String describeNew(String text) {
        return new NewButton(text).title();
    }

    /**
     * A closed integer range with a convenience constructor that parses "low-high".
     *
     * @param low lower bound
     * @param high upper bound, at least {@code low}
     */
    public record Range(int low, int high) {

        /** Canonical constructor: validates the bounds. */
        public Range {
            if (low > high) {
                throw new IllegalArgumentException(low + " > " + high);
            }
        }

        /**
         * Parses "3-9". Records must delegate to the canonical constructor with {@code this(...)}; the
         * prologue lets us split and check the text first instead of calling a static helper twice.
         *
         * @param text "low-high"
         */
        public Range(String text) {
            String[] parts = text.split("-", 2);                 // prologue: locals are fine
            if (parts.length != 2) {
                throw new IllegalArgumentException("expected low-high: " + text);
            }
            this(Integer.parseInt(parts[0].trim()), Integer.parseInt(parts[1].trim()));
        }
    }

    /**
     * Prints the walkthrough.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Flexible constructor bodies " + STATUS + " ==");
        out.println("new PositiveBigInteger(42) = " + new PositiveBigInteger(42));
        try {
            new PositiveBigInteger(-1);
        } catch (IllegalArgumentException e) {
            out.println("new PositiveBigInteger(-1) -> " + e.getMessage() + " (rejected before BigInteger ran)");
        }
        out.println("field assigned after super():  " + describeOld("OK"));
        out.println("field assigned before super(): " + describeNew("OK"));
        out.println("new Range(\"3-9\") = " + new Range("3-9"));
        try {
            new Range("9");
        } catch (IllegalArgumentException e) {
            out.println("new Range(\"9\") -> " + e.getMessage());
        }
    }

    /**
     * Runs the demo on the console.
     *
     * @param args unused
     */
    public static void main(String[] args) {
        demo(System.out);
    }
}
