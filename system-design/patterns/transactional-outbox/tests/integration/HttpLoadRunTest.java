package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.outbox.loadtest.HttpLoadRun;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * A small real-HTTP load run: concurrent clients, no errors, every event applied once.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class HttpLoadRunTest {

    @Test
    void concurrentClientsGetEveryEventAppliedExactlyOnce() throws Exception {
        HttpLoadRun.Result r = HttpLoadRun.run(4, 400);
        assertEquals(400, r.requests());
        assertEquals(0, r.errors());
        assertTrue(r.problems().isEmpty(), r.problems().toString());
        // Each client: 3 creates, 1 status change and 1 read out of every 5 requests.
        assertEquals(240, r.creates());
        assertEquals(80, r.updates());
        assertEquals(320, r.events());
    }
}
