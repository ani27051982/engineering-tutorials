package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java23.markdowndoc.MarkdownDocExample;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link MarkdownDocExample}: the javadoc arguments it builds and the sample
 * comment it shows. Running javadoc itself is the job of {@code MarkdownJavadocIntegrationTest}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class MarkdownDocExampleTest {

    /** The arguments name the output folder, the source path, -author and the package, in order. */
    @Test
    void javadocArgumentsAreComplete() {
        List<String> args = MarkdownDocExample.javadocArguments(Path.of("src"), Path.of("out"));
        assertEquals(List.of("-quiet", "-d", "out", "-sourcepath", "src", "-author", "com.example.geometry"), args);
    }

    /** Every line of a Markdown doc comment starts with three slashes. */
    @Test
    void sampleCommentUsesTripleSlash() {
        assertTrue(MarkdownDocExample.sampleComment().stream().allMatch(line -> line.startsWith("///")));
    }

    /** Block tags such as @return keep working inside Markdown comments. */
    @Test
    void sampleCommentEndsWithBlockTag() {
        List<String> lines = MarkdownDocExample.sampleComment();
        assertEquals("/// @return the area", lines.get(lines.size() - 1));
    }

    /** The sample tree really exists where the constant says, relative to the module folder. */
    @Test
    void samplesFolderExists() {
        assertTrue(MarkdownDocExample.SAMPLES.resolve("com/example/geometry/Circle.java").toFile().isFile());
    }
}
