package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.changelog.ChangeLogApplication;
import com.tutorials.changelog.examples.Examples;
import com.tutorials.changelog.sim.HttpLoadRun;
import com.tutorials.changelog.sim.LoadTestMain;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The programs behind {@code make run}, {@code make run-all} and {@code make load-test}, with the
 * invalidator on its own thread and real waiting.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class RealRunTest {

    private interface Program {
        void run() throws Exception;
    }

    private static String outputOf(Program program) throws Exception {
        PrintStream console = System.out;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
        try {
            program.run();
        } finally {
            System.setOut(console);
        }
        return captured.toString(StandardCharsets.UTF_8);
    }

    @Test
    void concurrentClientsAndARestartedInvalidatorLeaveNoStaleKey() throws Exception {
        HttpLoadRun.Result r = HttpLoadRun.run(4, 800);
        assertEquals(List.of(), r.problems());
        assertEquals(600, r.reads());
        assertEquals(200, r.writes());
    }

    @Test
    void theApplicationStartsOnTheGivenPort() throws Exception {
        String out = outputOf(() -> ChangeLogApplication.main(new String[] {"0"}));
        String base = out.substring(out.indexOf("http://")).strip();
        HttpClient http = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).build();
        HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create(base + "/health")).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals("{\"status\":\"ok\"}", r.body());
    }

    @Test
    void theExamplesPrintOneLineEach() throws Exception {
        List<String> lines = outputOf(() -> Examples.main(new String[0])).lines().toList();
        assertEquals(5, lines.size());
        assertTrue(lines.get(0).startsWith("{\"example\":\"crash_at_every_step\",\"result\":{"));
    }

    @Test
    void theLoadTestPrintsBothParts() throws Exception {
        String out = outputOf(() -> LoadTestMain.main(new String[] {"160"}));
        assertTrue(out.contains("(a) Simulation"), out);
        assertTrue(out.contains("the invalidator is down from second 8 to 10"), out);
        assertTrue(out.contains("120 GET and 40 PUT"), out);
        assertTrue(out.contains("metrics agree): OK"), out);
    }
}
