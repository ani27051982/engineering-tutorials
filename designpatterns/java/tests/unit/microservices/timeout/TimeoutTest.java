package unit.microservices.timeout;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import microservices.timeout.CallTimeoutException;
import microservices.timeout.Deadline;
import microservices.timeout.DeadlineExceededException;
import microservices.timeout.Downstream;
import microservices.timeout.ManualClock;
import microservices.timeout.SimulatedDownstream;
import microservices.timeout.TimeLimiter;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for Timeout.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class TimeoutTest {

    private final ManualClock clock = new ManualClock(0);

    @Test
    void fastAnswerIsReturned() {
        assertEquals("price", new TimeLimiter(clock).call(100, new SimulatedDownstream<>(clock, 40, "price")));
        assertEquals(40, clock.getAsLong());
    }

    @Test
    void slowCallGivesUpAtTheTimeout() {
        CallTimeoutException e = assertThrows(CallTimeoutException.class,
                () -> new TimeLimiter(clock).call(100, new SimulatedDownstream<>(clock, 250, "late")));
        assertEquals(504, e.httpStatus());
        assertEquals(100, clock.getAsLong());
    }

    @Test
    void finishingExactlyAtTheTimeoutIsInTime() {
        assertEquals("ok", new TimeLimiter(clock).call(100, new SimulatedDownstream<>(clock, 100, "ok")));
    }

    @Test
    void downstreamIgnoringItsTimeoutStillTimesOut() {
        Downstream<String> ignores = t -> {
            clock.advance(500);
            return "too late";
        };
        assertThrows(CallTimeoutException.class, () -> new TimeLimiter(clock).call(100, ignores));
    }

    @Test
    void deadlinePassesDownTheRemainingBudget() {
        Deadline deadline = new Deadline(clock, 1000);
        List<Long> given = new ArrayList<>();
        Downstream<Long> recording = t -> {
            given.add(t);
            clock.advance(300);
            return t;
        };
        deadline.call(recording);
        deadline.call(recording, 500);
        deadline.call(recording, 10_000);
        assertEquals(List.of(1000L, 500L, 400L), given);
        assertEquals(100, deadline.remainingMillis());
    }

    @Test
    void spentDeadlineStopsWithoutCalling() {
        Deadline deadline = new Deadline(clock, 100);
        SimulatedDownstream<String> slow = new SimulatedDownstream<>(clock, 500, "x");
        assertThrows(CallTimeoutException.class, () -> deadline.call(slow));
        assertTrue(deadline.isExpired());
        assertThrows(DeadlineExceededException.class, () -> deadline.call(slow));
        assertEquals(1, slow.calls());
        clock.advance(50);
        assertEquals(0, deadline.remainingMillis());
    }

    @Test
    void invalidArgumentsFail() {
        assertThrows(IllegalArgumentException.class, () -> new Deadline(clock, -1));
        assertThrows(IllegalArgumentException.class,
                () -> new TimeLimiter(clock).call(0, new SimulatedDownstream<>(clock, 1, "x")));
        assertThrows(IllegalArgumentException.class,
                () -> new Deadline(clock, 100).call(new SimulatedDownstream<>(clock, 1, "x"), 0));
        assertThrows(IllegalArgumentException.class, () -> new SimulatedDownstream<>(clock, -5, "x"));
    }
}
