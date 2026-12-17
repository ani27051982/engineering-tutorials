package com.tutorials.java15.sealedclasses;

import java.io.PrintStream;
import java.util.List;
import java.util.Locale;

/**
 * Sealed classes and interfaces (JEP 360, PREVIEW in Java 15, first preview).
 *
 * <p>A {@code sealed} type lists exactly which classes may extend or implement it
 * ({@code permits ...}). Every permitted subclass must itself say how the hierarchy continues:
 * <ul>
 *   <li>{@code final}: no further subclasses;</li>
 *   <li>{@code sealed}: further subclasses, but again only the permitted ones;</li>
 *   <li>{@code non-sealed}: open again, anybody may extend it.</li>
 * </ul>
 * This gives a closed set of alternatives that the compiler and the reader can rely on (a domain
 * model "a shape is a circle, a square or a rectangle"), without making the base type package
 * private or final. Later releases build on it: second preview in 16 (JEP 397), standard in 17
 * (JEP 409), and exhaustive pattern {@code switch} over sealed types in 21.
 *
 * <p><b>PREVIEW in Java 15:</b> compile and run with {@code --enable-preview} on JDK 15 exactly.
 * In Java 15 the reflection method that lists the permitted subclasses was
 * {@code Class.permittedSubclasses()} returning {@code ClassDesc[]}; Java 16 replaced it with
 * {@code getPermittedSubclasses()} returning {@code Class<?>[]}, so this lesson only uses the stable
 * {@link Class#isSealed()}.
 *
 * @author Animesh Kumar Dubey
 */
public final class SealedClassesExample {

    private SealedClassesExample() {
    }

    /**
     * The closed hierarchy: only the three listed classes may implement {@code Shape}.
     */
    public sealed interface Shape permits Circle, Square, Rectangle {
        /**
         * Area of the shape.
         *
         * @return the area
         */
        double area();
    }

    /** {@code final}: the hierarchy stops here. */
    public static final class Circle implements Shape {
        private final double radius;

        /**
         * Creates a circle.
         *
         * @param radius the radius
         */
        public Circle(double radius) {
            this.radius = radius;
        }

        @Override
        public double area() {
            return Math.PI * radius * radius;
        }
    }

    /** {@code sealed} again: only {@link ColoredSquare} may extend a square. */
    public static sealed class Square implements Shape permits ColoredSquare {
        final double side;

        /**
         * Creates a square.
         *
         * @param side the side length
         */
        public Square(double side) {
            this.side = side;
        }

        @Override
        public double area() {
            return side * side;
        }
    }

    /** The only permitted subclass of {@link Square}; it must again choose final/sealed/non-sealed. */
    public static final class ColoredSquare extends Square {
        private final String color;

        /**
         * Creates a colored square.
         *
         * @param side  the side length
         * @param color the color name
         */
        public ColoredSquare(double side, String color) {
            super(side);
            this.color = color;
        }

        /**
         * The color.
         *
         * @return the color name
         */
        public String color() {
            return color;
        }
    }

    /** {@code non-sealed}: re-opens the hierarchy, so any class may extend a rectangle. */
    public static non-sealed class Rectangle implements Shape {
        final double width;
        final double height;

        /**
         * Creates a rectangle.
         *
         * @param width  the width
         * @param height the height
         */
        public Rectangle(double width, double height) {
            this.width = width;
            this.height = height;
        }

        @Override
        public double area() {
            return width * height;
        }
    }

    /** Allowed without being listed anywhere, because {@link Rectangle} is non-sealed. */
    public static class RoundedRectangle extends Rectangle {
        /**
         * Creates a rounded rectangle.
         *
         * @param width  the width
         * @param height the height
         */
        public RoundedRectangle(double width, double height) {
            super(width, height);
        }
    }

    /**
     * A sealed abstract class WITHOUT a permits clause: when all subclasses are declared in the
     * same source file, the compiler infers the permitted list from them.
     */
    public abstract static sealed class Expr {
        /**
         * Evaluates the expression.
         *
         * @return its value
         */
        public abstract int eval();
    }

    /** A literal number (inferred as permitted because it is in the same compilation unit). */
    public static final class Num extends Expr {
        private final int value;

        /**
         * Creates a literal.
         *
         * @param value the number
         */
        public Num(int value) {
            this.value = value;
        }

        @Override
        public int eval() {
            return value;
        }
    }

    /** The sum of two expressions. */
    public static final class Add extends Expr {
        private final Expr left;
        private final Expr right;

        /**
         * Creates a sum.
         *
         * @param left  left operand
         * @param right right operand
         */
        public Add(Expr left, Expr right) {
            this.left = left;
            this.right = right;
        }

        @Override
        public int eval() {
            return left.eval() + right.eval();
        }
    }

    /**
     * Describes a shape. Because {@link Shape} is sealed, the three branches below cover every
     * possible shape; Java 15 has no exhaustive switch yet, so a final throw is still needed.
     *
     * @param shape any shape
     * @return a short description
     */
    public static String describe(Shape shape) {
        // instanceof with a binding variable is itself a preview in Java 15 (JEP 375).
        if (shape instanceof Circle c) {
            return "circle with area " + twoDecimals(c.area());
        } else if (shape instanceof ColoredSquare cs) {
            // test the more specific subclass first, or the Square branch would catch it
            return cs.color() + " square with area " + twoDecimals(cs.area());
        } else if (shape instanceof Square s) {
            return "square with area " + twoDecimals(s.area());
        } else if (shape instanceof Rectangle r) {
            return "rectangle " + r.width + " x " + r.height;
        }
        // Unreachable for well-formed code: nobody else can implement Shape.
        throw new IllegalStateException("unknown shape " + shape);
    }

    /**
     * Formats a number with two decimals and a dot, whatever the default locale is.
     *
     * @param value the number
     * @return e.g. {@code "3.14"}
     */
    static String twoDecimals(double value) {
        return String.format(Locale.ROOT, "%.2f", value);
    }

    /**
     * {@code sealed}, {@code permits} and {@code non-sealed} are contextual keywords: they only
     * mean something in a class header, so old code that used them as names still compiles.
     *
     * @return a string held in a variable called {@code permits}
     */
    public static String contextualKeywords() {
        String permits = "still a legal variable name";
        int sealed = 15;
        return permits + " (sealed = " + sealed + ")";
    }

    /**
     * Prints a deterministic walkthrough.
     *
     * @param out where to print
     */
    public static void demo(PrintStream out) {
        out.println("== Sealed classes [PREVIEW in Java 15, JEP 360] ==");
        List<Shape> shapes = List.of(new Circle(1), new Square(2), new ColoredSquare(3, "red"),
                new Rectangle(2, 5), new RoundedRectangle(1, 4));
        for (Shape shape : shapes) {
            out.println(shape.getClass().getSimpleName() + " -> " + describe(shape));
        }
        out.println("Shape.class.isSealed()     = " + Shape.class.isSealed());
        out.println("Square.class.isSealed()    = " + Square.class.isSealed());
        out.println("Rectangle.class.isSealed() = " + Rectangle.class.isSealed() + " (non-sealed)");
        out.println("Expr permits inferred, (1 + 2) + 4 = "
                + new Add(new Add(new Num(1), new Num(2)), new Num(4)).eval());
        out.println("contextual keywords: " + contextualKeywords());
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
