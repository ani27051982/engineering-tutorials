package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.writepolicies.sim.HttpLoadRun;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * A small version of the real HTTP load run ({@code make load-test} part b): concurrent
 * clients over every policy with the background flushes running. Only correctness is
 * checked, never speed.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class HttpLoadRunTest {

    @Test
    void concurrentClientsReadTheirWritesAndNothingIsLost() throws Exception {
        HttpLoadRun.Result r = HttpLoadRun.run(4, 720);
        assertEquals(720, r.requests());
        assertEquals(180, r.writes());
        assertEquals(0, r.errors());
        assertTrue(r.problems().isEmpty(), r.problems().toString());
    }
}
