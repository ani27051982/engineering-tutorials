package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tutorials.java11.timeunit.TimeUnitExample;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link TimeUnitExample}: exact conversions, truncation, saturation, null.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class TimeUnitExampleTest {

    /** Exact conversions. */
    @Test
    void exactConversions() {
        assertEquals(90, TimeUnitExample.convert(Duration.ofSeconds(90), TimeUnit.SECONDS));
        assertEquals(1_500, TimeUnitExample.convert(Duration.ofMillis(1500), TimeUnit.MILLISECONDS));
        assertEquals(2, TimeUnitExample.convert(Duration.ofHours(48), TimeUnit.DAYS));
        assertEquals(0, TimeUnitExample.convert(Duration.ZERO, TimeUnit.NANOSECONDS));
    }

    /** Converting to a coarser unit truncates toward zero. */
    @Test
    void truncatesTowardZero() {
        assertEquals(1, TimeUnitExample.convert(Duration.ofMillis(1999), TimeUnit.SECONDS));
        assertEquals(-1, TimeUnitExample.convert(Duration.ofMillis(-1999), TimeUnit.SECONDS));
        assertEquals(0, TimeUnitExample.convert(Duration.ofSeconds(59), TimeUnit.MINUTES));
    }

    /** Overflow saturates at Long.MAX_VALUE / Long.MIN_VALUE. */
    @Test
    void saturates() {
        assertEquals(Long.MAX_VALUE, TimeUnitExample.convert(Duration.ofDays(1_000_000), TimeUnit.NANOSECONDS));
        assertEquals(Long.MIN_VALUE, TimeUnitExample.convert(Duration.ofDays(-1_000_000), TimeUnit.NANOSECONDS));
    }

    /** Timeout arguments in milliseconds. */
    @Test
    void timeoutArguments() {
        assertEquals("2500, TimeUnit.MILLISECONDS", TimeUnitExample.asTimeoutArguments(Duration.ofMillis(2500)));
    }

    /** A null Duration is rejected. */
    @Test
    void nullDurationThrows() {
        assertThrows(NullPointerException.class, () -> TimeUnitExample.convert(null, TimeUnit.SECONDS));
    }
}
