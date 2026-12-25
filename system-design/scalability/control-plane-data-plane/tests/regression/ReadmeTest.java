package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.controlplane.examples.Tables;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Keeps the README true: its tables are those of the golden files, the tests and files that it
 * names exist.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class ReadmeTest {

    private static final Path README = Path.of("README.md");

    static Stream<String> names() {
        return GoldenScenarios.all().keySet().stream();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("names")
    void tablesAreInTheReadme(String name) throws IOException {
        List<String> page = Files.readAllLines(README);
        List<?> golden = Tables.of(name, GoldenFilesTest.JSON.readValue(GoldenFilesTest.GOLDEN.resolve(name + ".json")
                .toFile(), Map.class));
        List<Object> missing = new ArrayList<>(golden);
        missing.removeAll(page);
        assertEquals(List.of(), missing, "lines of " + name + " that are not in the README");
    }

    @Test
    void everyTestThatTheReadmeNamesExists() throws IOException {
        String code;
        try (Stream<Path> files = Files.walk(Path.of("tests"))) {
            code = files.filter(f -> f.toString().endsWith(".java")).map(ReadmeTest::read)
                    .collect(Collectors.joining());
        }
        Matcher named = Pattern.compile("`([A-Za-z]+Test)(?:\\.([A-Za-z0-9]+))?`").matcher(Files.readString(README));
        int found = 0;
        while (named.find()) {
            found++;
            assertTrue(code.contains("class " + named.group(1) + " "), "no test class " + named.group(1));
            assertTrue(named.group(2) == null || code.contains(" " + named.group(2) + "("), "no test " + named.group());
        }
        assertTrue(found > 20, "the failure modes name their tests, but only " + found + " were found");
    }

    @Test
    void everyRelativeLinkLeadsToAFile() throws IOException {
        Matcher link = Pattern.compile("\\]\\((?!https?:|#)([^)#]+)").matcher(Files.readString(README));
        while (link.find()) {
            assertTrue(Files.exists(Path.of(link.group(1))), "a dead link: " + link.group(1));
        }
    }

    private static String read(Path file) {
        try {
            return Files.readString(file);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
