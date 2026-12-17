/*
 * Sample for JEP 467 (Markdown documentation comments, standard in Java 23).
 * Author: Animesh Kumar Dubey
 *
 * MarkdownJavadocIntegrationTest runs the javadoc tool on this folder and checks that the
 * Markdown below became the expected HTML (strong, code, lists, tables, links).
 */
package com.example.geometry;

/// A circle in the plane, documented **entirely in Markdown**.
///
/// Features used here and checked by the integration test:
///
/// - a bulleted list
/// - inline code such as `radius()`
/// - a link to [Math#PI]
///
/// | Method   | Formula  |
/// |----------|----------|
/// | `area`   | π r²     |
/// | `circumference` | 2 π r |
///
/// ```
/// Circle c = new Circle(2.0);
/// double a = c.area();
/// ```
///
/// @param radius the radius, never negative
/// @author Animesh Kumar Dubey
public record Circle(double radius) {

    /// Validates the radius.
    ///
    /// @throws IllegalArgumentException if `radius` is negative
    public Circle {
        if (radius < 0) {
            throw new IllegalArgumentException("negative radius");
        }
    }

    /// Returns the area, _π r²_.
    ///
    /// @return the area
    public double area() {
        return Math.PI * radius * radius;
    }

    /// Returns the circumference, _2 π r_.
    ///
    /// @return the circumference
    public double circumference() {
        return 2 * Math.PI * radius;
    }
}
