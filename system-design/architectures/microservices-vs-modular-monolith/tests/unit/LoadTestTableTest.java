package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.architectures.sim.LoadTestMain;
import com.tutorials.architectures.sim.SimResult;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The table the load test prints: one header per scenario, one row per architecture, and the
 * instance counts at the end.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class LoadTestTableTest {

    private static SimResult result(String architecture, String scenario, boolean consistent) {
        return new SimResult(architecture, scenario, 1000, 100, 90, 5, 5, 94.7, 12.5, 40.0, 81.25, 800, 3, 2.0,
                9.5, 120, 1.5, 0, 2.0, 4, 1, 0, 0, 6, 16, 300, 200, 3, "api=2", 4.0, 50, 1.0, 2, 0, consistent,
                List.of());
    }

    @Test
    void printsOneHeaderPerScenarioAndOneRowPerRun() {
        List<SimResult> results = List.of(
                result("modular-monolith", "steady", true),
                result("microservices", "steady", true),
                result("microservices", "slow-payments", false));
        PrintStream original = System.out;
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        System.setOut(new PrintStream(bytes, true, StandardCharsets.UTF_8));
        try {
            LoadTestMain.printTable(results);
        } finally {
            System.setOut(original);
        }
        String out = bytes.toString(StandardCharsets.UTF_8);
        assertTrue(out.startsWith("(a) Deterministic simulation"), out);
        assertEquals(2, out.split("scenario: ", -1).length - 1, out);
        assertTrue(out.contains("scenario: steady"), out);
        assertTrue(out.contains("scenario: slow-payments"), out);
        assertTrue(out.contains("  modular-monolith        12.5    40.0    81.3   94.7     9.5      3"), out);
        assertTrue(out.contains(" yes\n") && out.contains("    NO\n"), out);
        assertTrue(out.contains("microservices        slow-payments                  instances at the end: api=2"),
                out);
    }
}
