package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.ridesharing.geo.GeoPoint;
import com.tutorials.ridesharing.pricing.FareQuote;
import com.tutorials.ridesharing.trip.IllegalTransitionException;
import com.tutorials.ridesharing.trip.Trip;
import com.tutorials.ridesharing.trip.TripStateMachine;
import com.tutorials.ridesharing.trip.TripStatus;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Example 4: the trip state machine.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class TripStateMachineTest {

    private static final Instant T0 = Instant.parse("2026-05-01T08:00:00Z");
    private static final FareQuote QUOTE = new FareQuote("u33dc", 1000, 1400, 168, 250, 168, 84, 100, 700);

    private static Trip newTrip() {
        return new Trip("trip-1", "r1", new GeoPoint(52.52, 13.405), new GeoPoint(52.53, 13.405), QUOTE, T0);
    }

    @Test
    void tableListsEveryAllowedMove() {
        assertEquals(EnumSet.of(TripStatus.MATCHED, TripStatus.CANCELLED), TripStateMachine.next(TripStatus.REQUESTED));
        assertEquals(EnumSet.of(TripStatus.ARRIVED, TripStatus.REQUESTED, TripStatus.CANCELLED),
                TripStateMachine.next(TripStatus.MATCHED));
        assertEquals(EnumSet.of(TripStatus.IN_PROGRESS, TripStatus.CANCELLED), TripStateMachine.next(TripStatus.ARRIVED));
        assertEquals(EnumSet.of(TripStatus.COMPLETED), TripStateMachine.next(TripStatus.IN_PROGRESS));
        assertTrue(TripStateMachine.next(TripStatus.COMPLETED).isEmpty());
        assertTrue(TripStateMachine.next(TripStatus.CANCELLED).isEmpty());
        assertTrue(TripStatus.COMPLETED.isFinal());
        assertFalse(TripStatus.ARRIVED.isFinal());
    }

    @Test
    void happyPathRecordsHistory() {
        Trip trip = newTrip();
        trip.moveTo(TripStatus.MATCHED, T0.plusSeconds(2), "d1");
        trip.moveTo(TripStatus.ARRIVED, T0.plusSeconds(200), "d1");
        trip.moveTo(TripStatus.IN_PROGRESS, T0.plusSeconds(260), "d1");
        trip.moveTo(TripStatus.COMPLETED, T0.plusSeconds(500), "d1");
        assertEquals(List.of(TripStatus.REQUESTED, TripStatus.MATCHED, TripStatus.ARRIVED, TripStatus.IN_PROGRESS,
                TripStatus.COMPLETED), trip.history().stream().map(Trip.Transition::status).toList());
        assertEquals(T0.plusSeconds(500), trip.history().get(4).at());
    }

    @Test
    void illegalMovesAreRejectedAndChangeNothing() {
        Trip trip = newTrip();
        IllegalTransitionException e = assertThrows(IllegalTransitionException.class,
                () -> trip.moveTo(TripStatus.IN_PROGRESS, T0, "skip ahead"));
        assertEquals(TripStatus.REQUESTED, e.from());
        assertEquals(TripStatus.IN_PROGRESS, e.to());
        assertEquals(TripStatus.REQUESTED, trip.status());
        assertEquals(1, trip.history().size());
        trip.moveTo(TripStatus.CANCELLED, T0, "rider");
        for (TripStatus s : TripStatus.values()) {
            assertThrows(IllegalTransitionException.class, () -> trip.moveTo(s, T0, "after cancel"));
        }
    }

    @Test
    void inProgressCannotBeCancelled() {
        Trip trip = newTrip();
        trip.moveTo(TripStatus.MATCHED, T0, "d1");
        trip.moveTo(TripStatus.ARRIVED, T0, "d1");
        trip.moveTo(TripStatus.IN_PROGRESS, T0, "d1");
        assertThrows(IllegalTransitionException.class, () -> trip.moveTo(TripStatus.CANCELLED, T0, "too late"));
    }
}
