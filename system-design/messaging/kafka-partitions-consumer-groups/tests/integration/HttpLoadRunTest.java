package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.tutorials.kafka.sim.HttpLoadRun;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * A small real HTTP load run: correctness only, never speed.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class HttpLoadRunTest {

    @Test
    void concurrentProducersAndAGroupConsumeEveryAcknowledgedRecordThroughABrokerCrash() throws Exception {
        HttpLoadRun.Result r = HttpLoadRun.run(4, 600);
        assertEquals(List.of(), r.problems());
        assertEquals(0, r.errors());
        assertEquals(600, r.produceRequests());
        assertEquals(6_000, r.records());
    }
}
