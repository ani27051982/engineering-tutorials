package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java24.newapis.NewApisExample;
import com.tutorials.java24.securitymanager.SecurityManagerExample;
import com.tutorials.java24.unsafewarnings.UnsafeMemoryAccessExample;
import java.io.IOException;
import java.io.Reader;
import java.time.Duration;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for the smaller Java 24 changes that can be checked in-process: the new
 * {@code Reader.of(CharSequence)} and {@code Process.waitFor(Duration)} methods, the permanently
 * disabled Security Manager (JEP 486) and the {@code MemorySegment} replacement for the
 * {@code sun.misc.Unsafe} memory methods that now warn (JEP 498). One nested class per topic.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class SmallApisTest {

    /** {@code Reader.of} and {@code Process.waitFor(Duration)}. */
    @Nested
    class NewApis {

        @Test
        void readerOfReadsEveryCharacter() {
            assertEquals(9, NewApisExample.charsReadThroughReader(new StringBuilder("gatherers")));
        }

        @Test
        void readerOfEmptyText() {
            assertEquals(0, NewApisExample.charsReadThroughReader(""));
        }

        @Test
        void readerOfIsClosable() {
            assertEquals("IOException", NewApisExample.readAfterClose());
        }

        @Test
        void readerOfSupportsMarkAndSkip() throws IOException {
            try (Reader reader = Reader.of("abcdef")) {
                assertTrue(reader.markSupported());
                assertEquals(2, reader.skip(2));
                reader.mark(10);
                assertEquals('c', reader.read());
                reader.reset();
                assertEquals('c', reader.read());
            }
        }

        @Test
        void readerOfRejectsNull() {
            assertThrows(NullPointerException.class, () -> Reader.of(null));
        }

        @Test
        void waitForWithADurationSeesTheChildExit() {
            assertEquals("exited 0", NewApisExample.waitForJavaVersion(Duration.ofMinutes(2)));
        }
    }

    /** JEP 486: no Security Manager can be installed at run time. */
    @Nested
    class SecurityManager {

        @Test
        void noSecurityManagerIsInstalled() {
            assertEquals("null", SecurityManagerExample.current());
        }

        @Test
        void installingOneThrows() {
            assertEquals("UnsupportedOperationException: Setting a Security Manager is not supported",
                    SecurityManagerExample.tryToInstall());
        }
    }

    /** JEP 498: the supported replacement, {@code MemorySegment}. */
    @Nested
    class MemorySegments {

        @Test
        void roundTripsALong() {
            assertEquals(Long.MIN_VALUE, UnsafeMemoryAccessExample.roundTripWithMemorySegment(Long.MIN_VALUE));
        }

        @Test
        void outOfBoundsAccessIsCheckedUnlikeUnsafe() {
            assertEquals("IndexOutOfBoundsException", UnsafeMemoryAccessExample.outOfBoundsAccess());
        }
    }
}
