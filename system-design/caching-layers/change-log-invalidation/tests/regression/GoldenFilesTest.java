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
 * Every scenario must still give exactly its golden file.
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

    static JsonNode golden(String name) throws IOException {
        return JSON.readTree(GOLDEN.resolve(name + ".json").toFile());
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("names")
    void scenarioMatchesItsGoldenFile(String name) throws IOException {
        // Written and read again, so that numbers have the same types on both sides.
        JsonNode actual = JSON.readTree(JSON.writeValueAsString(GoldenScenarios.all().get(name).get()));
        assertEquals(golden(name), actual, name + " changed; if that is right, run `make golden` and review the diff");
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
