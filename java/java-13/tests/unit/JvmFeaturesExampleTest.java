package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tutorials.java13.jvm.JavaProcess;
import com.tutorials.java13.jvm.JvmFeaturesExample;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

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

    /** A module folder without the sample makes javac fail; a file in place of the work folder is an I/O error. */
    @Test
    void buildSampleJarReportsCompileAndIoFailures(@TempDir Path dir) throws Exception {
        assertThrows(IllegalStateException.class, () -> JvmFeaturesExample.buildSampleJar(dir, dir.resolve("work")));
        Path file = Files.writeString(dir.resolve("not-a-folder"), "x");
        assertThrows(UncheckedIOException.class, () -> JvmFeaturesExample.buildSampleJar(dir, file));
    }

    /** A working folder that does not exist means the child JVM cannot start: an UncheckedIOException. */
    @Test
    void childJvmInAMissingFolderFailsToStart(@TempDir Path dir) {
        assertThrows(UncheckedIOException.class, () -> JavaProcess.run(dir.resolve("missing"), "-version"));
    }
}
