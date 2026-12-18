package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.parking.loadtest.HttpLoadRun;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The real HTTP half of the load test: concurrent gates on a free port with duplicate
 * entries, two gates exiting one ticket at once and payment timeouts injected. It checks
 * correctness only, never speed, which depends on the machine.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class HttpLoadRunTest {

    @Test
    void concurrentGatesNeverShareASpotNorChargeTwice() throws Exception {
        HttpLoadRun.Result r = HttpLoadRun.run(300, 1, 8);
        assertEquals(List.of(), r.problems());
        assertEquals(r.entered(), r.exited(), "every car that came in went out");
        assertTrue(r.entered() > 0);
        assertTrue(r.replays() > 0, "the duplicate requests were answered from the idempotency store");
        assertEquals(0L, ((Number) r.audit().get("doubleAssignedSpots")).longValue());
        assertEquals(0L, ((Number) r.audit().get("doubleCharges")).longValue());
    }
}
