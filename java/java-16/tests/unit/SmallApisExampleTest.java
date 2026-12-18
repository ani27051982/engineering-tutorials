package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tutorials.java16.smallapis.SmallApisExample;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link SmallApisExample}: long index checks, Reference.refersTo, absolute bulk
 * put, and hidden classes with class data.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class SmallApisExampleTest {

    @Test
    void longIndexChecks() {
        assertEquals(0L, SmallApisExample.checkedOffset(0, 1));
        assertEquals(Long.MAX_VALUE - 1, SmallApisExample.checkedOffset(Long.MAX_VALUE - 1, Long.MAX_VALUE));
        assertThrows(IndexOutOfBoundsException.class, () -> SmallApisExample.checkedOffset(-1, 10));
        assertThrows(IndexOutOfBoundsException.class, () -> SmallApisExample.checkedOffset(10, 10));
    }

    @Test
    void longRangeChecks() {
        assertEquals(0L, SmallApisExample.checkedRange(5, 5, 5));
        assertThrows(IndexOutOfBoundsException.class, () -> SmallApisExample.checkedRange(6, 5, 10));
        assertThrows(IndexOutOfBoundsException.class, () -> SmallApisExample.checkedRange(0, 11, 10));
    }

    @Test
    void refersTo() {
        assertEquals("refersTo(cached)=true, refersTo(other)=false, after clear refersTo(null)=true",
                SmallApisExample.weakReferenceChecks());
    }

    @Test
    void absolutePutLeavesPositionsAlone() {
        ByteBuffer target = ByteBuffer.wrap("____".getBytes(StandardCharsets.US_ASCII));
        ByteBuffer source = ByteBuffer.wrap("xy".getBytes(StandardCharsets.US_ASCII));
        assertEquals("_xy_", SmallApisExample.absolutePut(target, 1, source, 0, 2));
        assertEquals(0, target.position());
        assertEquals(0, source.position());
    }

    @Test
    void absolutePutOutOfBounds() {
        ByteBuffer target = ByteBuffer.allocate(2);
        ByteBuffer source = ByteBuffer.allocate(4);
        assertThrows(IndexOutOfBoundsException.class, () -> SmallApisExample.absolutePut(target, 1, source, 0, 3));
    }

    @Test
    void classDataReachesHiddenClass() {
        assertEquals("anything", SmallApisExample.hiddenClassWithData("anything"));
        assertEquals("no class data", SmallApisExample.ordinaryClassWithoutData());
    }

    /** Class data is mandatory: defineHiddenClassWithClassData rejects null, and the error is passed on as is. */
    @Test
    void hiddenClassNeedsNonNullData() {
        assertThrows(NullPointerException.class, () -> SmallApisExample.hiddenClassWithData(null));
    }
}
