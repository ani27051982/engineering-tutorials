/*
 * Sample program for the Java 17 tutorial (java/java-17/samples/sealed-shapes).
 * Author: Animesh Kumar Dubey
 *
 * This file is NOT part of the Maven build. integration.CompilerIntegrationTest compiles it with
 * javac (via javax.tools.ToolProvider) using "--release 17 --enable-preview" and runs it with
 * "java --enable-preview", to show the whole Java 17 workflow for a preview feature by hand:
 *
 *   javac --release 17 --enable-preview -d out ShapesApp.java
 *   java --enable-preview -cp out ShapesApp
 *
 * It combines the standard sealed classes of Java 17 (JEP 409) with records (Java 16) and the
 * PREVIEW pattern matching for switch of Java 17 (JEP 406).
 */

import java.util.List;
import java.util.Locale;

/**
 * Prints the area of a few shapes using an exhaustive pattern switch over a sealed interface.
 *
 * @author Animesh Kumar Dubey
 */
public class ShapesApp {

    /** The closed set of shapes: only these three records may implement it. */
    sealed interface Shape permits Circle, Square, Rectangle { }

    /** A circle; records are implicitly final, a valid leaf of a sealed hierarchy. */
    record Circle(double radius) implements Shape { }

    /** A square. */
    record Square(double side) implements Shape { }

    /** A rectangle. */
    record Rectangle(double width, double height) implements Shape { }

    /**
     * Area of any shape. No default branch: the compiler knows the three cases are all there is,
     * and would reject this switch if a fourth permitted shape were added without a case.
     *
     * @param shape the shape
     * @return its area
     */
    static double area(Shape shape) {
        return switch (shape) {
            case Circle c -> Math.PI * c.radius() * c.radius();
            case Square s -> s.side() * s.side();
            case Rectangle r -> r.width() * r.height();
        };
    }

    /**
     * Entry point: prints one line per shape.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        for (Shape shape : List.of(new Circle(1), new Square(3), new Rectangle(2, 5))) {
            System.out.println(shape + " -> " + String.format(Locale.ROOT, "%.2f", area(shape)));
        }
    }
}
