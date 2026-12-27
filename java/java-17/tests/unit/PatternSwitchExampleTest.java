package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tutorials.java17.patternswitch.PatternSwitchExample;
import com.tutorials.java17.sealedclasses.SealedClassesExample.Circle;
import com.tutorials.java17.sealedclasses.SealedClassesExample.Rectangle;
import com.tutorials.java17.sealedclasses.SealedClassesExample.Square;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link PatternSwitchExample} (pattern matching for switch, PREVIEW in Java 17,
 * JEP 406). The module is compiled with {@code --enable-preview}, so these run only on JDK 17.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class PatternSwitchExampleTest {

    /** case null handles null instead of the classic NullPointerException. */
    @Test
    void classifyHandlesNull() {
        assertEquals("null", PatternSwitchExample.classify(null));
    }

    /** The guarded case wins only when its condition holds; the boundary 100 is NOT large. */
    @Test
    void guardedPatternRespectsItsCondition() {
        assertEquals("integer 100", PatternSwitchExample.classify(100));
        assertEquals("large integer 101", PatternSwitchExample.classify(101));
        assertEquals("integer -5", PatternSwitchExample.classify(-5));
    }

    /** Type patterns for strings (with a parenthesized guard), arrays, lists and the default. */
    @Test
    void classifyByType() {
        assertEquals("blank string", PatternSwitchExample.classify(" \t"));
        assertEquals("blank string", PatternSwitchExample.classify(""));
        assertEquals("string \"x\"", PatternSwitchExample.classify("x"));
        assertEquals("long 3", PatternSwitchExample.classify(3L));
        assertEquals("int array of length 0", PatternSwitchExample.classify(new int[0]));
        assertEquals("list of 0", PatternSwitchExample.classify(List.of()));
        assertEquals("other Character", PatternSwitchExample.classify('c'));
    }

    /** Exhaustive switch over the sealed Shape: every permitted subtype has a branch. */
    @Test
    void perimeterCoversEveryShape() {
        assertEquals(2 * Math.PI, PatternSwitchExample.perimeter(new Circle(1)), 1e-12);
        assertEquals(8.0, PatternSwitchExample.perimeter(new Square(2)), 0.0);
        assertEquals(10.0, PatternSwitchExample.perimeter(new Rectangle(2, 3)), 0.0);
    }

    /** Without a case null, a pattern switch still throws NullPointerException for null. */
    @Test
    void perimeterOfNullThrows() {
        assertThrows(NullPointerException.class, () -> PatternSwitchExample.perimeter(null));
    }

    /** Guards split one type into several cases; the unguarded case catches the rest. */
    @Test
    void sizeOfUsesGuards() {
        assertEquals("big circle", PatternSwitchExample.sizeOf(new Circle(10.5)));
        assertEquals("circle", PatternSwitchExample.sizeOf(new Circle(10)));
        assertEquals("big square", PatternSwitchExample.sizeOf(new Square(11)));
        assertEquals("square", PatternSwitchExample.sizeOf(new Square(1)));
        assertEquals("rectangle that is really a square", PatternSwitchExample.sizeOf(new Rectangle(4, 4)));
        assertEquals("rectangle", PatternSwitchExample.sizeOf(new Rectangle(4, 5)));
    }

    /** case null, default: one branch for "anything else, null included". */
    @Test
    void actionMergesNullWithDefault() {
        assertEquals("starting", PatternSwitchExample.action("start"));
        assertEquals("starting", PatternSwitchExample.action("run"));
        assertEquals("stopping", PatternSwitchExample.action("stop"));
        assertEquals("ignored", PatternSwitchExample.action(null));
        assertEquals("ignored", PatternSwitchExample.action("STOP")); // constants are case-sensitive
    }

    /** A pattern switch statement: the total Object pattern catches what is left. */
    @Test
    void summarizeUsesTheTotalPattern() {
        assertEquals(List.of("S:0", "N:7", "O:Boolean"), PatternSwitchExample.summarize("", 7.9f, true));
        assertEquals(List.of(), PatternSwitchExample.summarize());
    }

    /** In Java 17 a total pattern (Object o) matches null as well, so its body must be ready for null. */
    @Test
    void totalPatternAlsoReceivesNull() {
        assertEquals(List.of("O:null", "S:2"), PatternSwitchExample.summarize(null, "ab"));
    }
}
