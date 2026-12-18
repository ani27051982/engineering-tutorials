// Author: Animesh Kumar Dubey
package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.pool.sim.HttpLoadRun;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * A small real HTTP run (the same code as {@code make load-test} part b). It checks
 * correctness only; speed depends on the machine and is not asserted.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class HttpLoadRunTest {

    @Test
    void shortRunHasNoErrorsAndReadsSeeTheirWrites() throws Exception {
        HttpLoadRun.Result r = HttpLoadRun.run(4, 800);
        assertEquals(java.util.List.of(), r.problems());
        assertEquals(0, r.errors());
        assertEquals(r.writes(), r.reads());
        assertTrue(r.requests() >= 800);
        assertTrue(r.created() <= 4 * 8 + 2, "no pool grew past its size");
    }
}
