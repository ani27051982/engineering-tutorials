package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tutorials.java23.preview.flexibleconstructors.FlexibleConstructorsExample;
import com.tutorials.java23.preview.flexibleconstructors.FlexibleConstructorsExample.PositiveBigInteger;
import com.tutorials.java23.preview.flexibleconstructors.FlexibleConstructorsExample.Range;
import java.math.BigInteger;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link FlexibleConstructorsExample} (JEP 482, second PREVIEW in Java 23):
 * validation before {@code super(...)}, field assignment in the prologue, and a record
 * constructor that computes arguments before {@code this(...)}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class FlexibleConstructorsPreviewTest {

    /** A valid value is a normal BigInteger. */
    @Test
    void positiveBigIntegerAcceptsPositive() {
        assertEquals(BigInteger.valueOf(7), new PositiveBigInteger(7));
    }

    /** Zero and negatives are rejected by the prologue, before BigInteger's constructor runs. */
    @Test
    void positiveBigIntegerRejectsZeroAndNegative() {
        assertThrows(IllegalArgumentException.class, () -> new PositiveBigInteger(0));
        assertThrows(IllegalArgumentException.class, () -> new PositiveBigInteger(Long.MIN_VALUE));
    }

    /** The classic trap: the superclass constructor sees the subclass field still null. */
    @Test
    void fieldAssignedAfterSuperIsNullDuringSuper() {
        assertEquals("[button null]", FlexibleConstructorsExample.describeOld("Save"));
    }

    /** The fix: assigning the field in the prologue makes it visible to the superclass constructor. */
    @Test
    void fieldAssignedBeforeSuperIsVisible() {
        assertEquals("[button Save]", FlexibleConstructorsExample.describeNew("Save"));
    }

    /** The parsing constructor trims spaces and delegates to the canonical one. */
    @Test
    void rangeParses() {
        assertEquals(new Range(3, 9), new Range(" 3 - 9 "));
        assertEquals(new Range(0, 0), new Range("0-0"));       // an empty-width range is allowed
    }

    /** Error paths: missing separator, non-number, and bounds in the wrong order. */
    @Test
    void rangeRejectsBadInput() {
        assertThrows(IllegalArgumentException.class, () -> new Range("7"));
        assertThrows(NumberFormatException.class, () -> new Range("a-b"));
        assertThrows(IllegalArgumentException.class, () -> new Range("9-3"));
    }
}
