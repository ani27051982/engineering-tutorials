package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java23.preview.implicitclasses.ImplicitClassesExample;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import support.Processes;

/**
 * Integration test for JEP 477 (third PREVIEW in Java 23): launches the implicitly declared class
 * sample with {@code --enable-preview --source 23} on the running JDK, which must be 23. The sample
 * uses {@code println} and {@code List} without any import, so it only compiles because of the two
 * implicit imports that are new in this preview.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class ImplicitClassLaunchPreviewTest {

    /** Arguments are greeted in one line, then counted. */
    @Test
    void implicitClassRunsWithArguments() throws Exception {
        String output = launch("Ada", "Duke");
        assertTrue(output.contains("Hello, Ada and Duke!\n"), output);
        assertTrue(output.contains("names greeted: 2\n"), output);
    }

    /** Without arguments the sample greets the world. */
    @Test
    void implicitClassRunsWithoutArguments() throws Exception {
        String output = launch();
        assertTrue(output.contains("Hello, world!\n"), output);
        assertTrue(output.contains("names greeted: 1\n"), output);
    }

    /**
     * Runs the sample in a child JVM and returns what it printed.
     *
     * <p>In Java 23, {@code java.io.IO.println} writes to {@code System.console()}, not to
     * {@code System.out}. The child's output is a pipe, not a terminal, so the test asks for the
     * JLine-based console ({@code -Djdk.console=jdk.internal.le}), which also works on a pipe, and
     * reads stdout and stderr together.
     *
     * @param args program arguments
     * @return stdout followed by stderr
     * @throws Exception if the child cannot be started
     */
    private static String launch(String... args) throws Exception {
        List<String> command = new ArrayList<>(ImplicitClassesExample.launchCommand(
                Processes.java(), ImplicitClassesExample.SAMPLE, args));
        command.add(1, "-Djdk.console=jdk.internal.le");     // a launcher option: before the file
        Processes.Result result = Processes.run(command);
        assertEquals(0, result.exitCode(), result.stderr());
        return result.stdout() + result.stderr();
    }
}
