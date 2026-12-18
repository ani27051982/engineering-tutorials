package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.architectures.sim.HttpLoadRun;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * A small version of the real HTTP load run ({@code make load-test} part b): concurrent
 * shopping sessions in both modes, checkouts contending for a few hot products. Only
 * correctness is checked, never speed.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class HttpLoadRunTest {

    @Test
    void concurrentCheckoutsAreAllConfirmedAndStockAddsUp() throws Exception {
        HttpLoadRun.Result r = HttpLoadRun.run(4, 600);
        assertEquals(600, r.requests());
        assertEquals(60, r.checkouts().get("monolith"));
        assertEquals(60, r.checkouts().get("microservices"));
        assertEquals(0, r.errors());
        assertTrue(r.problems().isEmpty(), r.problems().toString());
    }
}
