package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tutorials.controlplane.examples.Examples;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Every scenario must still give exactly what its golden file says.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class GoldenFilesTest {

    static final Path GOLDEN = Path.of("tests", "regression", "golden");
    static final ObjectMapper JSON = new ObjectMapper();

    static Stream<String> names() {
        return GoldenScenarios.all().keySet().stream();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("names")
    void scenarioMatchesItsGoldenFile(String name) throws IOException {
        JsonNode expected = JSON.readTree(GOLDEN.resolve(name + ".json").toFile());
        // Written and read again, so that numbers have the same types on both sides.
        JsonNode actual = JSON.readTree(JSON.writeValueAsString(GoldenScenarios.results().get(name)));
        assertEquals(expected, actual, name + " changed; if that is right, run `make golden` and review the diff");
    }

    @Test
    void theExamplesArePrintedAsTablesAndAsJson() {
        String tables = Examples.text(GoldenScenarios.results(), false);
        String json = Examples.text(GoldenScenarios.results(), true);
        for (String name : Examples.all().keySet()) {
            assertTrue(tables.contains("== " + name + "\n\n|"), name);
            assertTrue(json.contains("{\"example\":\"" + name + "\",\"result\":{"), name);
        }
    }

    @Test
    void everyGoldenFileHasAScenario() throws IOException {
        try (Stream<Path> files = Files.list(GOLDEN)) {
            Set<String> onDisk = files.map(f -> f.getFileName().toString().replace(".json", ""))
                    .collect(Collectors.toSet());
            assertEquals(GoldenScenarios.all().keySet(), onDisk);
        }
    }
}
