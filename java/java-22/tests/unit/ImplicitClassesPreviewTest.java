package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java22.preview.implicitclasses.ImplicitClassesExample;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link ImplicitClassesExample} (second PREVIEW in Java 22, JEP 463).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ImplicitClassesPreviewTest {

    /** Preview source launch needs --enable-preview and --source 22 before the file. */
    @Test
    void commandTargetsSource22WithPreview() {
        assertEquals(List.of("java", "--enable-preview", "--source", "22", "H.java"),
                ImplicitClassesExample.launchCommand("java", Path.of("H.java")));
    }

    /** Java 22's launch protocol prefers main(String[]) over main(). */
    @Test
    void protocolPrefersStringArrayMain() {
        assertTrue(ImplicitClassesExample.launchProtocol().get(0).startsWith("main(String[] args)"));
    }

    /** The sample file the integration test launches exists. */
    @Test
    void sampleExists() {
        assertTrue(Files.isRegularFile(ImplicitClassesExample.SAMPLE));
    }
}
