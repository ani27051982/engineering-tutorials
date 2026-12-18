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
 * The deterministic golden-file generator. Tagged {@code golden}, which the pom excludes
 * by default, so it only runs through {@code make golden}.
 *
 * <p>It lives in the test tree (rather than as a {@code main} method) so that it runs with
 * the same classpath as the tests, Jackson included, with no extra Maven plugin.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("golden")
class GoldenFileGenerator {

    @Test
    void writeGoldenFiles() throws IOException {
        ObjectMapper json = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
        Files.createDirectories(GoldenFilesTest.GOLDEN);
        for (Map.Entry<String, Supplier<Object>> scenario : GoldenScenarios.all().entrySet()) {
            var path = GoldenFilesTest.GOLDEN.resolve(scenario.getKey() + ".json");
            Files.writeString(path, json.writeValueAsString(stable(scenario.getValue().get())) + "\n");
            System.out.println("wrote " + path);
        }
    }

    /**
     * Copies maps whose iteration order is not fixed ({@code Map.of} changes order from one
     * JVM run to the next) into sorted maps, so that rerunning the generator rewrites the
     * golden files byte for byte. Ordered maps keep their order.
     *
     * @param value a scenario result
     * @return the same value with a deterministic key order everywhere
     */
    static Object stable(Object value) {
        if (value instanceof java.util.Map<?, ?> map) {
            java.util.Map<String, Object> out = map instanceof java.util.LinkedHashMap<?, ?>
                    || map instanceof java.util.SortedMap<?, ?> || map instanceof java.util.EnumMap<?, ?>
                    ? new java.util.LinkedHashMap<>() : new java.util.TreeMap<>();
            map.forEach((k, v) -> out.put(String.valueOf(k), stable(v)));
            return out;
        }
        if (value instanceof java.util.List<?> list) {
            return list.stream().map(GoldenFileGenerator::stable).toList();
        }
        return value;
    }
}
