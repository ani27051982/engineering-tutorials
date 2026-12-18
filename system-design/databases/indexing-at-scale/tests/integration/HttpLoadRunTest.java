package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.indexing.IndexingService;
import com.tutorials.indexing.sim.HttpLoadRun;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * A small version of the real HTTP load run ({@code make load-test} part b): concurrent clients
 * inserting, querying through indexes and the sharded copy while an online index build runs.
 * Only correctness is checked, never speed.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class HttpLoadRunTest {

    @Test
    void concurrentClientsReadTheirWritesWhileAnIndexIsBuiltOnline() throws Exception {
        IndexingService.Config small = new IndexingService.Config(10_000, 2_000, 1_000, 500, 1, 4_000, true, 42);
        HttpLoadRun.Result r = HttpLoadRun.run(4, 640, small);
        assertEquals(640, r.requests());
        assertEquals(0, r.errors());
        assertTrue(r.indexBuiltOnline());
        assertTrue(r.problems().isEmpty(), r.problems().toString());
    }
}
