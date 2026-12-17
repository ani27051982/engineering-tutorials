package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.ridesharing.dispatch.DriverRegistry;
import com.tutorials.ridesharing.dispatch.DriverStatus;
import java.util.NoSuchElementException;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Example 3 (part): driver status and the atomic reservation.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class DriverRegistryTest {

    private final DriverRegistry registry = new DriverRegistry();

    @Test
    void aDriverCanBeReservedOnlyOnce() {
        registry.online("d1");
        assertTrue(registry.tryReserve("d1", "trip-1"));
        assertFalse(registry.tryReserve("d1", "trip-2"), "second rider must pick someone else");
        assertEquals(DriverStatus.RESERVED, registry.status("d1"));
        assertEquals("trip-1", registry.tripOf("d1").orElseThrow());
    }

    @Test
    void releaseOnlyFreesTheTripTheDriverHolds() {
        registry.online("d1");
        registry.tryReserve("d1", "trip-1");
        assertFalse(registry.release("d1", "trip-9"));
        assertEquals(DriverStatus.RESERVED, registry.status("d1"));
        assertTrue(registry.release("d1", "trip-1"));
        assertTrue(registry.isAvailable("d1"));
    }

    @Test
    void locationPingDoesNotFreeABusyDriver() {
        registry.online("d1");
        registry.tryReserve("d1", "trip-1");
        assertEquals(DriverStatus.RESERVED, registry.online("d1"));
        registry.startTrip("d1", "trip-1");
        assertEquals(DriverStatus.ON_TRIP, registry.online("d1"));
    }

    @Test
    void offlineRulesAndUnknownDrivers() {
        registry.online("d1");
        registry.offline("d1");
        assertFalse(registry.tryReserve("d1", "trip-1"), "offline drivers are not offered trips");
        assertEquals(DriverStatus.AVAILABLE, registry.online("d1"));
        registry.tryReserve("d1", "trip-1");
        assertThrows(IllegalStateException.class, () -> registry.offline("d1"));
        assertThrows(IllegalStateException.class, () -> registry.startTrip("d1", "trip-2"));
        assertThrows(NoSuchElementException.class, () -> registry.status("ghost"));
        assertFalse(registry.tryReserve("ghost", "trip-1"));
        assertEquals(1, registry.snapshot().size());
    }
}
