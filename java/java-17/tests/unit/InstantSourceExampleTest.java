package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java17.instantsource.InstantSourceExample.ManualTime;
import com.tutorials.java17.instantsource.InstantSourceExample.Session;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for the {@code InstantSource} example (Java 17): a session that depends only on
 * "the current instant" can be tested with a hand-driven source instead of a real clock.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class InstantSourceExampleTest {

    private static final Instant START = Instant.parse("2021-09-14T10:00:00Z");

    /** The session is active until, but not at, its expiry instant. */
    @Test
    void sessionExpiresExactlyAtTtl() {
        ManualTime time = new ManualTime(START);
        Session session = new Session(time, Duration.ofSeconds(10));
        time.advance(Duration.ofSeconds(9));
        assertTrue(session.isActive());
        assertEquals(Duration.ofSeconds(1), session.remaining());
        time.advance(Duration.ofSeconds(1));
        assertFalse(session.isActive());
        assertEquals(Duration.ZERO, session.remaining());
    }

    /** remaining() never goes negative after expiry. */
    @Test
    void remainingIsClampedAtZero() {
        ManualTime time = new ManualTime(START);
        Session session = new Session(time, Duration.ofMinutes(1));
        time.advance(Duration.ofHours(5));
        assertEquals(Duration.ZERO, session.remaining());
    }

    /** A zero TTL means the session is never active. */
    @Test
    void zeroTtlIsNeverActive() {
        assertFalse(new Session(InstantSource.fixed(START), Duration.ZERO).isActive());
    }

    /** The factory methods: fixed, offset, tick. */
    @Test
    void staticFactories() {
        InstantSource fixed = InstantSource.fixed(START);
        assertEquals(START, fixed.instant());
        assertEquals(START.toEpochMilli(), fixed.millis());
        assertEquals(START.minusSeconds(60), InstantSource.offset(fixed, Duration.ofSeconds(-60)).instant());
        InstantSource odd = InstantSource.fixed(Instant.parse("2021-09-14T10:00:59.999Z"));
        assertEquals(Instant.parse("2021-09-14T10:00:00Z"), InstantSource.tick(odd, Duration.ofMinutes(1)).instant());
    }

    /** withZone turns any InstantSource into a Clock, which still reports the same instant. */
    @Test
    void withZoneMakesAClock() {
        var clock = new ManualTime(START).withZone(ZoneOffset.UTC);
        assertEquals(START, clock.instant());
        assertEquals(ZoneOffset.UTC, clock.getZone());
    }

    /** InstantSource.system() reads the real system clock, so it lies between two Instant.now() calls. */
    @Test
    void systemSourceFollowsTheSystemClock() {
        Instant before = Instant.now();
        Instant now = InstantSource.system().instant();
        Instant after = Instant.now();
        assertFalse(now.isBefore(before));
        assertFalse(now.isAfter(after));
    }
}
