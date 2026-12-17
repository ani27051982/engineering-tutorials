package unit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tutorials.java13.bytebuffer.ByteBufferBulkExample;
import java.nio.ByteBuffer;
import java.nio.ReadOnlyBufferException;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link ByteBufferBulkExample}: absolute bulk access and slices.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ByteBufferBulkExampleTest {

    /** Absolute reads and writes leave the position alone. */
    @Test
    void absoluteAccessKeepsPosition() {
        ByteBuffer buffer = ByteBuffer.wrap(new byte[] {0, 1, 2, 3, 4, 5});
        buffer.position(2);
        assertArrayEquals(new byte[] {3, 4}, ByteBufferBulkExample.readAt(buffer, 3, 2));
        ByteBufferBulkExample.writeAt(buffer, 0, new byte[] {9, 9});
        assertEquals(2, buffer.position());
        assertArrayEquals(new byte[] {9, 9, 2, 3, 4, 5}, buffer.array());
    }

    /** The Java 12 workaround gives the same bytes and restores the position. */
    @Test
    void java12WorkaroundMatches() {
        ByteBuffer buffer = ByteBuffer.wrap(new byte[] {1, 2, 3, 4});
        buffer.position(1);
        assertArrayEquals(ByteBufferBulkExample.readAt(buffer, 2, 2), ByteBufferBulkExample.readAtJava12(buffer, 2, 2));
        assertEquals(1, buffer.position());
    }

    /** Slices share content but not position or limit. */
    @Test
    void sliceIsAView() {
        ByteBuffer buffer = ByteBuffer.wrap(new byte[] {1, 2, 3, 4, 5});
        ByteBuffer slice = ByteBufferBulkExample.view(buffer, 1, 3);
        assertEquals(0, slice.position());
        assertEquals(3, slice.limit());
        slice.put(0, (byte) 7);
        assertEquals(7, buffer.get(1));
    }

    /** Out-of-range access and read-only buffers fail. */
    @Test
    void errors() {
        ByteBuffer buffer = ByteBuffer.allocate(4);
        assertThrows(IndexOutOfBoundsException.class, () -> ByteBufferBulkExample.readAt(buffer, 3, 2));
        assertThrows(IndexOutOfBoundsException.class, () -> ByteBufferBulkExample.view(buffer, 2, 5));
        assertThrows(ReadOnlyBufferException.class,
                () -> ByteBufferBulkExample.writeAt(buffer.asReadOnlyBuffer(), 0, new byte[1]));
    }
}
