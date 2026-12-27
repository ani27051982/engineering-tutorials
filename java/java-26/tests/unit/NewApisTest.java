package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java26.newapis.NewApisExample;
import java.io.IOException;
import java.nio.ByteOrder;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for the small Java 26 API additions in {@link NewApisExample}: Duration MIN/MAX,
 * Instant.plusSaturating, version 7 UUIDs, closeable processes, the ByteOrder enum and the GC CPU
 * time of MemoryMXBean.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class NewApisTest {

    private static final Instant START = Instant.parse("2026-03-17T00:00:00Z");

    @Test
    void durationMaxAndMinAreTheExtremes() {
        assertEquals(Long.MAX_VALUE, Duration.MAX.getSeconds());
        assertEquals(999_999_999, Duration.MAX.getNano());
        assertEquals(Long.MIN_VALUE, Duration.MIN.getSeconds());
        assertTrue(Duration.MIN.isNegative());
    }

    @Test
    void plusSaturatingAddsNormallyInRange() {
        assertEquals(START.plusSeconds(30), NewApisExample.deadline(START, Duration.ofSeconds(30)));
    }

    @Test
    void plusSaturatingClampsInsteadOfThrowing() {
        assertThrows(ArithmeticException.class, () -> START.plus(Duration.MAX)); // the old way overflows
        assertEquals(Instant.MAX, NewApisExample.deadline(START, Duration.MAX));
        assertEquals(Instant.MIN, NewApisExample.deadline(START, Duration.MIN));
    }

    @Test
    void ofEpochMillisMakesAVersion7Uuid() {
        UUID id = NewApisExample.timeOrderedId(START.toEpochMilli());
        assertEquals(7, id.version());
        assertEquals(2, id.variant()); // the IETF (RFC 9562) variant
        assertEquals(START.toEpochMilli(), NewApisExample.epochMillisOf(id));
    }

    @Test
    void version7UuidsAreRandomWithinTheSameMillisecond() {
        long ms = START.toEpochMilli();
        assertFalse(NewApisExample.timeOrderedId(ms).equals(NewApisExample.timeOrderedId(ms)));
    }

    @Test
    void version7UuidsSortByTimestamp() {
        long ms = START.toEpochMilli();
        List<UUID> ids = new ArrayList<>();
        for (int i = 9; i >= 0; i--) {
            ids.add(NewApisExample.timeOrderedId(ms + i * 1000L));
        }
        Collections.sort(ids);
        for (int i = 0; i < ids.size(); i++) {
            assertEquals(ms + i * 1000L, NewApisExample.epochMillisOf(ids.get(i)));
        }
    }

    @Test
    void ofEpochMillisRejectsNegativeTimestamps() {
        assertThrows(IllegalArgumentException.class, () -> UUID.ofEpochMillis(-1));
    }

    @Test
    void processCloseLeavesNoRunningChild() {
        assertEquals("exit=0, alive after close=false", NewApisExample.runAndClose());
    }

    /** Nobody calls waitFor() here: close() itself waits for the child to end. */
    @Test
    void processCloseWaitsForAChildThatIsStillRunning() throws IOException {
        Process child = new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-version").start();
        child.close();
        assertFalse(child.isAlive());
    }

    @Test
    void byteOrderIsAnEnumUsableInSwitch() {
        assertTrue(ByteOrder.class.isEnum());
        assertEquals(List.of(ByteOrder.BIG_ENDIAN, ByteOrder.LITTLE_ENDIAN).size(), ByteOrder.values().length);
        assertTrue(NewApisExample.describe(ByteOrder.nativeOrder()).contains("endian"));
    }

    @Test
    void gcCpuTimeIsNanosecondsOrMinusOne() {
        System.gc(); // make sure at least one collection happened
        long nanos = NewApisExample.gcCpuTimeNanos();
        // After a collection a JVM that can measure it reports more than zero.
        assertTrue(nanos == -1 || nanos > 0, "got " + nanos);
    }
}
