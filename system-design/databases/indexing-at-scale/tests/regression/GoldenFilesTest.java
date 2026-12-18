package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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
 * Every scenario must still produce exactly its golden JSON file.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class GoldenFilesTest {

    static final Path GOLDEN = Path.of("tests", "regression", "golden");
    private static final ObjectMapper JSON = new ObjectMapper();

    static Stream<String> scenarioNames() {
        return GoldenScenarios.all().keySet().stream();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("scenarioNames")
    void scenarioMatchesGoldenFile(String name) throws IOException {
        JsonNode expected = JSON.readTree(GOLDEN.resolve(name + ".json").toFile());
        // Serialise and parse again rather than valueToTree: a long 5 becomes a
        // LongNode but the same 5 read from a file is an IntNode, and the two are
        // not equal even though the JSON is identical.
        JsonNode actual = JSON.readTree(JSON.writeValueAsString(GoldenScenarios.all().get(name).get()));
        assertEquals(expected, actual,
                name + " changed; if that is intended run `make golden` and review the diff");
    }

    @Test
    void everyGoldenFileHasAScenario() throws IOException {
        try (Stream<Path> files = Files.list(GOLDEN)) {
            Set<String> onDisk = files.map(p -> p.getFileName().toString().replace(".json", ""))
                    .collect(Collectors.toSet());
            assertEquals(GoldenScenarios.all().keySet(), onDisk);
        }
    }
}
