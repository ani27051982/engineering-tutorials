package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.messagequeue.loadtest.HttpLoadRun;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The real half of the load test: the HTTP server on a free port (port 0) under concurrent
 * clients. Timings depend on the machine, so only correctness is asserted.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class HttpLoadRunTest {

    @Test
    void concurrentProduceAndFetchLoseNothingAndMetricsAgree() throws Exception {
        HttpLoadRun.Result r = HttpLoadRun.run(4, 800);

        assertTrue(r.problems().isEmpty(), () -> "correctness problems: " + r.problems());
        assertEquals(0, r.errors());
        assertEquals(800, r.produced() + r.fetched());
        assertTrue(r.produced() > 0 && r.fetched() > 0, "the mix should contain both produce and fetch");
    }
}
