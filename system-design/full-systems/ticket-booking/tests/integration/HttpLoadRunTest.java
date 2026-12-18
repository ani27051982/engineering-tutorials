// Author: Animesh Kumar Dubey
package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.tickets.loadtest.HttpLoadRun;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * A short real HTTP load run: many clients racing for the same seats, with declined cards,
 * payment timeouts and resent bookings. Only correctness is asserted, never speed.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class HttpLoadRunTest {

    @Test
    void racingClientsNeverGetTheSameSeatAndEveryPaidBookingHasTickets() throws Exception {
        HttpLoadRun.Result r = HttpLoadRun.run(6, 1_500);
        assertEquals(java.util.List.of(), r.problems());
        assertEquals(0, r.errors());
        assertTrue(r.requests() >= 1_500, "ran the whole budget: " + r.requests());
        assertTrue(r.confirmed() > 0 && r.seatsSold() > 0, r.toString());
        assertTrue(r.holdsTaken() > 0, "clients really did race for the same seats: " + r);
    }
}
