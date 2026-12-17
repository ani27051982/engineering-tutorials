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
        assertTrue(r.events() >= r.creates());
    }
}
