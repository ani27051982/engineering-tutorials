package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.degradation.loadtest.HttpLoadRun;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The real HTTP half of the load test: concurrent clients on a free port with faults
 * injected halfway, checking correctness only (never speed, which depends on the machine).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class HttpLoadRunTest {

    @Test
    void concurrentPagesWithFaultsKeepHeadersBodiesLogsAndMetricsInAgreement() throws Exception {
        HttpLoadRun.Result r = HttpLoadRun.run(1_500, 12);
        assertEquals(List.of(), r.problems());
        assertEquals(1_500, r.full() + r.degraded() + r.failed());
        assertTrue(r.degraded() > 0, "the injected faults show up as degraded pages");
        assertTrue(r.checkouts() > 0);
    }
}
