package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java22.multifilelaunch.MultiFileLaunchExample;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import support.Processes;

/**
 * Integration test for JEP 458: runs the multi-file samples with the source launcher of the JDK
 * that runs the tests (22 or newer), with no javac step and no class path.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class MultiFileLaunchIntegrationTest {

    /** Main.java uses Greeter.java from the same folder; only Main.java is named on the command line. */
    @Test
    void secondFileInSameFolderIsCompiledOnDemand() throws Exception {
        Processes.Result result = Processes.run(MultiFileLaunchExample.launchCommand(
                Processes.java(), MultiFileLaunchExample.SIMPLE_MAIN, "Ada"));
        assertEquals(0, result.exitCode(), result.stderr());
        assertEquals("Hello, Ada!\n", result.stdout());
    }

    /** A packaged entry point finds helpers in other packages under the derived source root. */
    @Test
    void classesFromOtherPackagesAreFoundUnderTheSourceRoot() throws Exception {
        Processes.Result result = Processes.run(MultiFileLaunchExample.launchCommand(
                Processes.java(), MultiFileLaunchExample.PACKAGED_MAIN));
        assertEquals(0, result.exitCode(), result.stderr());
        assertEquals("== multi-file launch ==\n", result.stdout());
    }

    /** A program that refers to a class that does not exist anywhere still fails to compile. */
    @Test
    void missingClassIsStillACompileError(@TempDir Path dir) throws Exception {
        Path main = dir.resolve("Broken.java");
        Files.writeString(main, "class Broken { public static void main(String[] a) { new Missing(); } }");
        Processes.Result result = Processes.run(MultiFileLaunchExample.launchCommand(Processes.java(), main));
        assertEquals(1, result.exitCode());
        assertTrue(result.stderr().contains("Missing"), result.stderr());
    }
}
