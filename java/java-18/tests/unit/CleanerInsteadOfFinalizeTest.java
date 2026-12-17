package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java18.finalization.CleanerInsteadOfFinalize;
import com.tutorials.java18.finalization.CleanerInsteadOfFinalize.NativeBuffer;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link CleanerInsteadOfFinalize} (JEP 421): explicit close releases exactly
 * once, in try-with-resources order, and {@code Object.finalize()} is marked for removal.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class CleanerInsteadOfFinalizeTest {

    @BeforeEach
    void clearLog() {
        CleanerInsteadOfFinalize.resetLog();
    }

    @Test
    void closeRunsTheCleaningAction() {
        new NativeBuffer("t1").close();
        assertEquals(List.of("t1"), CleanerInsteadOfFinalize.released());
    }

    @Test
    void closingTwiceRunsTheActionOnce() {
        NativeBuffer buffer = new NativeBuffer("t2");
        buffer.close();
        buffer.close();
        assertEquals(1, CleanerInsteadOfFinalize.cleanRuns());
    }

    @Test
    void tryWithResourcesClosesInReverseOrder() {
        try (NativeBuffer first = new NativeBuffer("first"); NativeBuffer second = new NativeBuffer("second")) {
            assertEquals("data from first", first.read());
            assertEquals("data from second", second.read());
        }
        assertEquals(List.of("second", "first"), CleanerInsteadOfFinalize.released());
    }

    @Test
    void readAfterCloseFails() {
        NativeBuffer buffer = new NativeBuffer("t3");
        buffer.close();
        assertThrows(IllegalStateException.class, buffer::read);
    }

    @Test
    void nothingIsReleasedWhileStillOpen() {
        try (NativeBuffer buffer = new NativeBuffer("t4")) {
            buffer.read();
            assertTrue(CleanerInsteadOfFinalize.released().isEmpty());
        }
    }

    @Test
    void objectFinalizeIsDeprecatedForRemoval() {
        assertTrue(CleanerInsteadOfFinalize.finalizeIsDeprecatedForRemoval());
    }
}
