package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java21.instancemain.InstanceMainExample;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link InstanceMainExample} (PREVIEW in Java 21, JEP 445): the command line and
 * the sample files it points to. Launching them is the integration suite's job.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class InstanceMainExampleTest {

    /** Source-file mode with a preview needs --enable-preview and --source 21 before the file. */
    @Test
    void commandEnablesPreviewForSourceMode() {
        assertEquals(List.of("java", "--enable-preview", "--source", "21", "A.java", "x"),
                InstanceMainExample.launchCommand("java", Path.of("A.java"), "x"));
    }

    /** Java 21's launcher tries static main(String[]) first, then three more candidates. */
    @Test
    void lookupOrderPrefersStaticMainWithArgs() {
        assertEquals("static void main(String[] args)", InstanceMainExample.mainMethodLookupOrder().get(0));
        assertEquals(4, InstanceMainExample.mainMethodLookupOrder().size());
    }

    /** The sample files the integration test launches are where the example says. */
    @Test
    void samplesExist() {
        assertTrue(Files.isRegularFile(InstanceMainExample.SAMPLES.resolve("HelloUnnamed.java")));
        assertTrue(Files.isRegularFile(InstanceMainExample.SAMPLES.resolve("InstanceMainLauncher.java")));
    }
}
