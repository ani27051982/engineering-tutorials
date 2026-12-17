package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.tutorials.java11.sourcelaunch.SourceLaunchExample;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link SourceLaunchExample}'s command lines (the launches themselves are in the
 * integration suite).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class SourceLaunchExampleTest {

    /** A .java file goes first, the program arguments after it. */
    @Test
    void sourceFileCommand() {
        assertEquals(List.of(Path.of("A.java").toString(), "x", "y"),
                SourceLaunchExample.sourceFileCommand(Path.of("A.java"), "x", "y"));
    }

    /** A script without .java needs --source 11 in front. */
    @Test
    void scriptCommand() {
        assertEquals(List.of("--source", "11", "run"), SourceLaunchExample.scriptCommand(Path.of("run")));
    }
}
