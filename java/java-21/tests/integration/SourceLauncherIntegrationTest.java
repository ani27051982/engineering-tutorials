package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.tutorials.java21.instancemain.InstanceMainExample;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import support.Processes;

/**
 * Integration test for JEP 445 (PREVIEW in Java 21): launches the sample source files with the
 * single-file source launcher of the running JDK, exactly as a beginner would type it.
 *
 * <p>This is the only honest way to test unnamed classes: they cannot be part of the Maven build
 * because they have no package and no class name.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class SourceLauncherIntegrationTest {

    /** The source launcher runs a file with no class declaration and an instance main() (preview in 21). */
    @Test
    void unnamedClassWithInstanceMainRuns() throws Exception {
        Processes.Result result = Processes.run(InstanceMainExample.launchCommand(
                Processes.java(), InstanceMainExample.SAMPLES.resolve("HelloUnnamed.java")));
        assertEquals(0, result.exitCode(), result.stderr());
        assertEquals("Hello from an unnamed class\nNO BOILERPLATE!\n", result.stdout());
    }

    /** A named class with a non-static main(String[]) gets the program arguments. */
    @Test
    void namedClassWithInstanceMainReceivesArguments() throws Exception {
        Processes.Result result = Processes.run(InstanceMainExample.launchCommand(
                Processes.java(), InstanceMainExample.SAMPLES.resolve("InstanceMainLauncher.java"), "x", "y"));
        assertEquals(0, result.exitCode(), result.stderr());
        assertEquals("args: x,y\n", result.stdout());
    }

    /** Without --enable-preview the same file must be rejected: previews are strictly opt-in. */
    @Test
    void unnamedClassNeedsEnablePreview() throws Exception {
        Processes.Result result = Processes.run(Processes.javaCommand(
                InstanceMainExample.SAMPLES.resolve("HelloUnnamed.java").toString()));
        assertEquals(1, result.exitCode());
    }
}
