package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.tutorials.java22.preview.implicitclasses.ImplicitClassesExample;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import support.Processes;

/**
 * Integration test for JEP 463 (second PREVIEW in Java 22): launches the implicitly declared
 * class sample with {@code --enable-preview --source 22} on the running JDK, which must be 22.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class ImplicitClassLaunchPreviewTest {

    /** The launcher compiles the class-less file and calls its instance main(String[]) with the argument. */
    @Test
    void implicitClassWithInstanceMainRuns() throws Exception {
        Processes.Result result = Processes.run(ImplicitClassesExample.launchCommand(
                Processes.java(), ImplicitClassesExample.SAMPLE, "Duke"));
        assertEquals(0, result.exitCode(), result.stderr());
        assertEquals("Hello, Duke!\n", result.stdout());
    }

    /** Without arguments the sample falls back to greeting the world. */
    @Test
    void defaultArgumentWhenNoneGiven() throws Exception {
        Processes.Result result = Processes.run(ImplicitClassesExample.launchCommand(
                Processes.java(), ImplicitClassesExample.SAMPLE));
        assertEquals(0, result.exitCode(), result.stderr());
        assertEquals("Hello, world!\n", result.stdout());
    }
}
