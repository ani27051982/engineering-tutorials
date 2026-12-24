package regression;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.function.Supplier;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Writes the golden files. It has the tag {@code golden}, which the pom leaves out, so it runs
 * only through {@code make golden}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("golden")
class GoldenFileGenerator {

    @Test
    void writeGoldenFiles() throws IOException {
        ObjectMapper json = new ObjectMapper();
        Files.createDirectories(GoldenFilesTest.GOLDEN);
        for (Map.Entry<String, Supplier<Object>> scenario : GoldenScenarios.all().entrySet()) {
            Path path = GoldenFilesTest.GOLDEN.resolve(scenario.getKey() + ".json");
            Files.writeString(path, json.writerWithDefaultPrettyPrinter()
                    .writeValueAsString(scenario.getValue().get()) + "\n");
            System.out.println("wrote " + path);
        }
    }
}
