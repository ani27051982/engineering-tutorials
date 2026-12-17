package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.tutorials.saga.loadtest.HttpLoadRun;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The real HTTP half of the load test: concurrent clients on a free port with a faulty
 * bus, checking correctness only (never speed, which depends on the machine).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class HttpLoadRunTest {

    @Test
    void concurrentOrdersRetriesAndReadsLeaveEverySagaEndedAndConsistent() throws Exception {
        HttpLoadRun.Result r = HttpLoadRun.run(4, 1_200);
        assertEquals(List.of(), r.problems());
        assertEquals(0, r.errors());
        assertEquals(1_200, r.requests());
        assertEquals(0, r.inconsistent());
    }
}
