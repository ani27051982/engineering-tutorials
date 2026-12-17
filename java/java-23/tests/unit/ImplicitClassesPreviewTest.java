package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java23.preview.implicitclasses.ImplicitClassesExample;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link ImplicitClassesExample} (JEP 477, third PREVIEW in Java 23): the launch
 * command and the rules it documents. Launching the sample is in
 * {@code ImplicitClassLaunchPreviewTest}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ImplicitClassesPreviewTest {

    /** Source-file mode with previews needs both --enable-preview and --source 23, before the file. */
    @Test
    void launchCommandEnablesPreviewForSource23() {
        List<String> command = ImplicitClassesExample.launchCommand("java", Path.of("A.java"), "x");
        assertEquals(List.of("java", "--enable-preview", "--source", "23", "A.java", "x"), command);
    }

    /** Without program arguments the command ends with the file. */
    @Test
    void launchCommandWithoutArguments() {
        List<String> command = ImplicitClassesExample.launchCommand("java", Path.of("A.java"));
        assertEquals("A.java", command.get(command.size() - 1));
    }

    /** The two implicit imports that are new in Java 23 are documented. */
    @Test
    void implicitImportsMentionIoAndJavaBase() {
        List<String> lines = ImplicitClassesExample.implicitImports();
        assertTrue(lines.get(0).contains("java.io.IO"));
        assertTrue(lines.get(1).contains("import module java.base"));
    }

    /** main(String[]) is preferred over main(). */
    @Test
    void launchProtocolOrder() {
        assertTrue(ImplicitClassesExample.launchProtocol().get(0).startsWith("main(String[] args)"));
    }

    /** The sample file exists where the constant points. */
    @Test
    void sampleExists() {
        assertTrue(ImplicitClassesExample.SAMPLE.toFile().isFile());
    }
}
