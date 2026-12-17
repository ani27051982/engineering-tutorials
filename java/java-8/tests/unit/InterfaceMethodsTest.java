package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.tutorials.java8.interfacemethods.InterfaceMethodsExample;
import com.tutorials.java8.interfacemethods.InterfaceMethodsExample.Bilingual;
import com.tutorials.java8.interfacemethods.InterfaceMethodsExample.Child;
import com.tutorials.java8.interfacemethods.InterfaceMethodsExample.Circle;
import com.tutorials.java8.interfacemethods.InterfaceMethodsExample.Londoner;
import com.tutorials.java8.interfacemethods.InterfaceMethodsExample.Shape;
import java.util.Arrays;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link InterfaceMethodsExample}: inherited and overridden defaults, static
 * interface factories and the three conflict-resolution rules.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class InterfaceMethodsTest {

    @Test
    void defaultMethodUsesOverriddenNameAndAbstractArea() {
        assertEquals("circle with area 3.14", new Circle(1).describe());
    }

    @Test
    void staticFactoryReturnsShapeWithInheritedDefaults() {
        Shape square = Shape.square(2);
        assertEquals(4.0, square.area(), 1e-9);
        assertEquals("shape", square.name()); // default not overridden by the lambda
    }

    @Test
    void conflictRules() {
        assertEquals("Hi from the class", new Child().hello());       // rule 1: class wins
        assertEquals("Hello, mate", new Londoner().hello());          // rule 2: more specific wins
        assertEquals("Hello / Bonjour", new Bilingual().hello());     // rule 3: explicit X.super
    }

    @Test
    void reflectionReportsDefaultAndStaticMethods() {
        assertEquals(Arrays.asList("area:abstract", "describe:default", "name:default", "square:static"),
                InterfaceMethodsExample.reflectShapeMethods());
    }
}
