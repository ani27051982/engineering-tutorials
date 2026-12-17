package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.eventsourcing.loadtest.HttpLoadRun;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * A small real HTTP load run: concurrent clients, then correctness checks on balances,
 * read-your-writes and metrics. It asserts correctness only, never speed.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class HttpLoadRunTest {

    @Test
    void concurrentClientsKeepEveryBalanceAndCounterCorrect() throws Exception {
        HttpLoadRun.Result r = HttpLoadRun.run(4, 1_500);
        assertTrue(r.problems().isEmpty(), r.problems().toString());
        assertEquals(0, r.errors());
        assertEquals(1_500, r.requests());
        assertEquals(r.requests(), r.commands() + r.queries());
    }
}
