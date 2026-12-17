package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tutorials.java13.jvm.JvmFeaturesExample;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link JvmFeaturesExample}'s command lines (real runs are in the integration suite).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class JvmFeaturesExampleTest {

    /** Training and production command lines. */
    @Test
    void cdsCommands() {
        Path jar = Path.of("a.jar");
        Path jsa = Path.of("a.jsa");
        assertEquals(List.of("-XX:ArchiveClassesAtExit=a.jsa", "-cp", "a.jar", "CdsApp"), JvmFeaturesExample.archiveAtExitArgs(jar, jsa));
        assertEquals("-XX:SharedArchiveFile=a.jsa", JvmFeaturesExample.useArchiveArgs(jar, jsa).get(0));
    }

    /** ZGC uncommit flags and validation. */
    @Test
    void zgcFlags() {
        assertEquals("-XX:ZUncommitDelay=5", JvmFeaturesExample.zgcUncommitFlags(5).get(2));
        assertThrows(IllegalArgumentException.class, () -> JvmFeaturesExample.zgcUncommitFlags(-1));
    }
}
