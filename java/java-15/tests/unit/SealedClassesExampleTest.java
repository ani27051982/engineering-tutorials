package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java15.sealedclasses.SealedClassesExample;
import com.tutorials.java15.sealedclasses.SealedClassesExample.Add;
import com.tutorials.java15.sealedclasses.SealedClassesExample.Circle;
import com.tutorials.java15.sealedclasses.SealedClassesExample.ColoredSquare;
import com.tutorials.java15.sealedclasses.SealedClassesExample.Expr;
import com.tutorials.java15.sealedclasses.SealedClassesExample.Num;
import com.tutorials.java15.sealedclasses.SealedClassesExample.Rectangle;
import com.tutorials.java15.sealedclasses.SealedClassesExample.RoundedRectangle;
import com.tutorials.java15.sealedclasses.SealedClassesExample.Shape;
import com.tutorials.java15.sealedclasses.SealedClassesExample.Square;
import java.lang.reflect.Modifier;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link SealedClassesExample} (PREVIEW in Java 15): dispatch over the closed
 * hierarchy and the sealed / final / non-sealed modifiers as seen by reflection.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class SealedClassesExampleTest {

    @Test
    void describesEveryPermittedShape() {
        assertEquals("circle with area 3.14", SealedClassesExample.describe(new Circle(1)));
        assertEquals("square with area 4.00", SealedClassesExample.describe(new Square(2)));
        assertEquals("blue square with area 1.00", SealedClassesExample.describe(new ColoredSquare(1, "blue")));
        assertEquals("rectangle 2.0 x 3.0", SealedClassesExample.describe(new Rectangle(2, 3)));
    }

    /** A subclass of the non-sealed Rectangle is handled by the Rectangle branch. */
    @Test
    void nonSealedBranchAcceptsUnknownSubclasses() {
        assertEquals("rectangle 1.0 x 1.0", SealedClassesExample.describe(new RoundedRectangle(1, 1)));
    }

    @Test
    void sealedFlagsAsSeenByReflection() {
        assertTrue(Shape.class.isSealed());
        assertTrue(Square.class.isSealed());
        assertTrue(Expr.class.isSealed());
        assertFalse(Rectangle.class.isSealed());
        assertFalse(Circle.class.isSealed());
        assertTrue(Modifier.isFinal(Circle.class.getModifiers()));
        assertTrue(Modifier.isFinal(ColoredSquare.class.getModifiers()));
    }

    @Test
    void inferredPermitsStillEvaluate() {
        assertEquals(10, new Add(new Num(3), new Add(new Num(3), new Num(4))).eval());
    }

    @Test
    void contextualKeywordsAreLegalNames() {
        assertEquals("still a legal variable name (sealed = 15)", SealedClassesExample.contextualKeywords());
    }
}
