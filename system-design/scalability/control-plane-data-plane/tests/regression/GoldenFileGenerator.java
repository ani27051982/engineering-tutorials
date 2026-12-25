package regression;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Writes the golden files. Its tag {@code golden} is left out by the pom, so it only runs through
 * {@code make golden}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("golden")
class GoldenFileGenerator {

    @Test
    void writeGoldenFiles() throws IOException {
        Files.createDirectories(GoldenFilesTest.GOLDEN);
        for (String name : GoldenScenarios.all().keySet()) {
            Path file = GoldenFilesTest.GOLDEN.resolve(name + ".json");
            Files.writeString(file, GoldenFilesTest.JSON.writerWithDefaultPrettyPrinter()
                    .writeValueAsString(GoldenScenarios.results().get(name)) + "\n");
            System.out.println("wrote " + file);
        }
    }
}
