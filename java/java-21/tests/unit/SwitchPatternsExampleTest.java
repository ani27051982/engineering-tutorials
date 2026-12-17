package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tutorials.java21.switchpatterns.SwitchPatternsExample;
import com.tutorials.java21.switchpatterns.SwitchPatternsExample.Circle;
import com.tutorials.java21.switchpatterns.SwitchPatternsExample.Compass;
import com.tutorials.java21.switchpatterns.SwitchPatternsExample.Rectangle;
import com.tutorials.java21.switchpatterns.SwitchPatternsExample.Triangle;
import com.tutorials.java21.switchpatterns.SwitchPatternsExample.Vertical;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Unit tests for {@link SwitchPatternsExample}: exhaustive sealed switches, guards, null
 * handling and qualified enum constants.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class SwitchPatternsExampleTest {

    /** The sealed hierarchy makes the switch exhaustive: every permitted shape has a branch. */
    @Test
    void areaOfEveryPermittedShape() {
        assertEquals(Math.PI, SwitchPatternsExample.area(new Circle(1)), 1e-12);
        assertEquals(6.0, SwitchPatternsExample.area(new Rectangle(2, 3)));
        assertEquals(10.0, SwitchPatternsExample.area(new Triangle(4, 5)));
    }

    /** A when guard splits one type into cases (square vs rectangle). */
    @Test
    void guardsRefineTheMatch() {
        assertEquals("square 2.0", SwitchPatternsExample.classify(new Rectangle(2, 2)));
        assertEquals("rectangle 2.0x3.0", SwitchPatternsExample.classify(new Rectangle(2, 3)));
        assertEquals("degenerate circle", SwitchPatternsExample.classify(new Circle(0)));
        assertEquals("circle r=1.5", SwitchPatternsExample.classify(new Circle(1.5)));
    }

    /** case null handles a null selector inside the switch. */
    @Test
    void caseNullHandlesNullSelector() {
        assertEquals("no shape", SwitchPatternsExample.classify(null));
        assertEquals("something else: null", SwitchPatternsExample.describe(null));
    }

    /** Without case null a null selector still throws NullPointerException. */
    @Test
    void withoutCaseNullANullSelectorThrows() {
        assertThrows(NullPointerException.class, () -> SwitchPatternsExample.areaWithoutNullCase(null));
    }

    /** Switching over Object with type and guarded patterns. */
    @Test
    void objectSwitchWithTypeAndGuardPatterns() {
        assertEquals("negative int -1", SwitchPatternsExample.describe(-1));
        assertEquals("int 0", SwitchPatternsExample.describe(0));
        assertEquals("long 9", SwitchPatternsExample.describe(9L));
        assertEquals("blank string", SwitchPatternsExample.describe(""));
        assertEquals("string of length 2", SwitchPatternsExample.describe("ab"));
        assertEquals("int array of length 0", SwitchPatternsExample.describe(new int[0]));
        assertEquals("something else: 1.5", SwitchPatternsExample.describe(1.5));
    }

    /** Every constant of both enums must be handled by the exhaustive switch. */
    @ParameterizedTest
    @EnumSource(Compass.class)
    void everyCompassDirectionHasAnAxis(Compass direction) {
        String axis = SwitchPatternsExample.axis(direction);
        assertEquals(direction == Compass.NORTH || direction == Compass.SOUTH ? "north-south" : "east-west", axis);
    }

    /** Qualified enum constants as case labels across a sealed interface. */
    @Test
    void verticalDirections() {
        assertEquals("vertical", SwitchPatternsExample.axis(Vertical.DOWN));
    }
}
