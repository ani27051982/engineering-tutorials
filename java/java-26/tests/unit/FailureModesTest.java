package unit;

import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tutorials.java26.aotcache.AotCacheAnyGcExample;
import com.tutorials.java26.support.JavaLauncher;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * I/O failures in the helpers that build JARs and start child JVMs surface as
 * {@link UncheckedIOException} instead of being swallowed.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class FailureModesTest {

    /** A class file that is not there cannot go into the JAR. */
    @Test
    void writeJarFailsForAMissingClassFile(@TempDir Path dir) {
        assertThrows(UncheckedIOException.class,
                () -> AotCacheAnyGcExample.writeJar(dir, dir.resolve("app.jar"), List.of("does/not/Exist.class")));
    }

    /** A child JVM cannot start in a folder that does not exist. */
    @Test
    void childJvmInAMissingFolderFailsToStart(@TempDir Path dir) {
        assertThrows(UncheckedIOException.class,
                () -> JavaLauncher.run(dir.resolve("missing"), List.of("-version")));
    }
}
