package regression;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Loads the shared golden files from {@code ../fixtures/regression/<name>.json}, relative to this
 * language folder (Surefire runs with the project base directory as working directory). The same
 * files are read by all six languages and are produced by {@code tools/generate_fixtures.py}.
 *
 * @author Animesh Kumar Dubey
 */
final class Fixtures {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** The value the fixtures use for "this operation must fail". */
    static final String ERROR = "error";

    private Fixtures() {
    }

    static JsonNode load(String name) {
        Path path = Path.of("..", "fixtures", "regression", name + ".json");
        try {
            return MAPPER.readTree(path.toFile());
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read fixture " + path.toAbsolutePath(), e);
        }
    }

    static List<String> strings(JsonNode array) {
        List<String> out = new ArrayList<>();
        array.forEach(n -> out.add(n.asText()));
        return out;
    }

    static List<Long> longs(JsonNode array) {
        List<Long> out = new ArrayList<>();
        array.forEach(n -> out.add(n.asLong()));
        return out;
    }

    static Map<String, Integer> ints(JsonNode object) {
        Map<String, Integer> out = new LinkedHashMap<>();
        object.fields().forEachRemaining(e -> out.put(e.getKey(), e.getValue().asInt()));
        return out;
    }
}
