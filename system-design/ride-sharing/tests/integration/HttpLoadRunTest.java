package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.ridesharing.loadtest.HttpLoadRun;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * A small real HTTP load run: concurrent clients pinging, searching, requesting (and
 * retrying) trips and driving them to the end, then correctness checks. It asserts
 * correctness only, never speed.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class HttpLoadRunTest {

    @Test
    void concurrentClientsNeverShareADriverAndRetriesNeverDuplicateATrip() throws Exception {
        HttpLoadRun.Result r = HttpLoadRun.run(4, 1_500);
        assertTrue(r.problems().isEmpty(), r.problems().toString());
        assertEquals(0, r.errors());
        assertEquals(r.tripRequests(), r.replays(), "every trip request was retried once and replayed");
        assertEquals(1_500 + r.replays(), r.requests(), "each retry is one extra request");
        assertTrue(r.completed() > 0, "trips ran to the end");
    }
}
