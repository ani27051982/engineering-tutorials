package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tutorials.java12.iostreams.SkipNBytesExample;
import java.io.EOFException;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link SkipNBytesExample}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class SkipNBytesExampleTest {

    /** The header is skipped exactly. */
    @Test
    void skipsHeader() throws Exception {
        assertEquals("data", SkipNBytesExample.payloadAfterHeader("1234data".getBytes(StandardCharsets.UTF_8)));
        assertEquals("", SkipNBytesExample.payloadAfterHeader(new byte[4]).replace("\0", ""));
    }

    /** Too short: EOFException instead of a silent partial skip. */
    @Test
    void tooShortThrows() {
        assertThrows(EOFException.class, () -> SkipNBytesExample.payloadAfterHeader(new byte[3]));
    }

    /** The old skip just reports fewer bytes. */
    @Test
    void legacySkipIsSilent() {
        assertEquals(3, SkipNBytesExample.legacySkip(new byte[3], 10));
        assertEquals(0, SkipNBytesExample.legacySkip(new byte[0], 10));
    }
}
