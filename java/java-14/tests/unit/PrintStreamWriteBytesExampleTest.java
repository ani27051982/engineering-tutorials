package unit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java14.iostreams.PrintStreamWriteBytesExample;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@code PrintStream.writeBytes}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class PrintStreamWriteBytesExampleTest {

    /** Bytes are copied unchanged, including multi-byte UTF-8 sequences. */
    @Test
    void bytesAreCopiedAsTheyAre() {
        byte[] raw = "\u00fcn\u00ef".getBytes(StandardCharsets.UTF_8);
        assertArrayEquals(raw, PrintStreamWriteBytesExample.capture(raw));
    }

    /** An empty array writes nothing. */
    @Test
    void emptyArray() {
        assertEquals(0, PrintStreamWriteBytesExample.capture(new byte[0]).length);
    }

    /** A null array is a programming error: NullPointerException. */
    @Test
    void nullArrayThrows() {
        assertThrows(NullPointerException.class, () -> PrintStreamWriteBytesExample.capture(null));
    }

    /** I/O failures set the error flag instead of throwing. */
    @Test
    void failuresAreFlagged() {
        assertTrue(PrintStreamWriteBytesExample.errorIsFlaggedNotThrown());
    }
}
