package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java22.multifilelaunch.MultiFileLaunchExample;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link MultiFileLaunchExample} (JEP 458): command lines and source-root logic.
 * Launching the samples is in the integration suite.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class MultiFileLaunchExampleTest {

    /** The launch command is just java plus the entry file: no javac step. */
    @Test
    void commandNeedsNoCompilerStep() {
        assertEquals(List.of("java", "Main.java", "a"), MultiFileLaunchExample.launchCommand("java", Path.of("Main.java"), "a"));
    }

    /** For a file in the unnamed package the source root is its own folder. */
    @Test
    void sourceRootOfUnnamedPackageIsTheFileFolder() {
        assertEquals(Path.of("samples", "multifile"), MultiFileLaunchExample.sourceRoot(MultiFileLaunchExample.SIMPLE_MAIN, ""));
    }

    /** For a packaged file the package folders are stripped to find the root. */
    @Test
    void sourceRootStripsPackageFolders() {
        assertEquals(Path.of("samples", "multifile-packages"),
                MultiFileLaunchExample.sourceRoot(MultiFileLaunchExample.PACKAGED_MAIN, "com.example.app"));
    }

    /** Error path: a file whose folders do not match its package is rejected. */
    @Test
    void mismatchedPackageIsAnError() {
        assertThrows(IllegalArgumentException.class,
                () -> MultiFileLaunchExample.sourceRoot(Path.of("src", "x", "App.java"), "com.example.app"));
    }

    /** The sample sources the integration test launches exist. */
    @Test
    void sampleFilesExist() {
        assertTrue(Files.isRegularFile(MultiFileLaunchExample.SIMPLE_MAIN));
        assertTrue(Files.isRegularFile(MultiFileLaunchExample.SIMPLE_MAIN.resolveSibling("Greeter.java")));
        assertTrue(Files.isRegularFile(MultiFileLaunchExample.PACKAGED_MAIN));
    }
}
