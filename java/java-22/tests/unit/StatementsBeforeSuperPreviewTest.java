package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tutorials.java22.preview.statementsbeforesuper.StatementsBeforeSuperExample.PositiveBigInteger;
import com.tutorials.java22.preview.statementsbeforesuper.StatementsBeforeSuperExample.Range;
import com.tutorials.java22.preview.statementsbeforesuper.StatementsBeforeSuperExample.Square;
import java.math.BigInteger;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for the statements-before-super examples (PREVIEW in Java 22, JEP 447).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class StatementsBeforeSuperPreviewTest {

    /** A valid value passes the check and reaches BigInteger's constructor. */
    @Test
    void validArgumentReachesSuperclass() {
        assertEquals(BigInteger.valueOf(7), new PositiveBigInteger(7));
    }

    /** An invalid value fails in the prologue, before super(...) runs. */
    @Test
    void invalidArgumentFailsBeforeSuper() {
        assertThrows(IllegalArgumentException.class, () -> new PositiveBigInteger(0));
    }

    /** Locals computed before super(...) replace a static helper method. */
    @Test
    void localsComputedBeforeSuper() {
        assertEquals("square(4) area=16", new Square(4).describe());
        assertEquals("square(0) area=0", new Square(0).describe());
        assertThrows(IllegalArgumentException.class, () -> new Square(-1));
    }

    /** A record constructor parses its text before delegating with this(...). */
    @Test
    void parsingBeforeThisInARecord() {
        assertEquals(new Range(1, 5), new Range(" 1 - 5 "));
        assertThrows(IllegalArgumentException.class, () -> new Range("nope"));
        assertThrows(IllegalArgumentException.class, () -> new Range("9-1")); // canonical check still runs
    }
}
