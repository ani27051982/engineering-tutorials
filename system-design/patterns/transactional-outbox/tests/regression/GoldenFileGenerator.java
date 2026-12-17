package regression;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Map;
import java.util.function.Supplier;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The deterministic golden-file generator. Tagged {@code golden}, which the pom
 * excludes by default, so it only runs through {@code make golden}.
 *
 * <p>It lives in the test tree (rather than as a {@code main} method) so that it
 * runs with the same classpath as the tests, Jackson included, with no extra
 * Maven plugin.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("golden")
class GoldenFileGenerator {

    @Test
    void writeGoldenFiles() throws IOException {
        ObjectMapper json = new ObjectMapper()
                .enable(SerializationFeature.INDENT_OUTPUT)
                .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
        Files.createDirectories(GoldenFilesTest.GOLDEN);
        for (Map.Entry<String, Supplier<Object>> scenario : GoldenScenarios.all().entrySet()) {
            var path = GoldenFilesTest.GOLDEN.resolve(scenario.getKey() + ".json");
            Files.writeString(path, json.writeValueAsString(scenario.getValue().get()) + "\n");
            System.out.println("wrote " + path);
        }
    }
}
