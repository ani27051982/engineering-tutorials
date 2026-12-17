package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tutorials.java8.nio.FilesStreamsExample;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Arrays;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Unit tests for {@link FilesStreamsExample}, each on a fresh sample tree in a JUnit temp folder.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class FilesStreamsTest {

    @TempDir
    Path root;

    @BeforeEach
    void createTree() throws Exception {
        FilesStreamsExample.createSampleTree(root);
    }

    @Test
    void linesGroupedByLevel() throws Exception {
        assertEquals("{ERROR=1, INFO=2, WARN=1}", FilesStreamsExample.levelCounts(root.resolve("logs/2014/app.log")).toString());
    }

    @Test
    void listIsShallowWalkIsDeep() throws Exception {
        assertEquals(Arrays.asList("logs", "src"), FilesStreamsExample.children(root));
        assertEquals(Arrays.asList("logs/2014/app.log", "logs/server.log", "src/Main.java"), FilesStreamsExample.allFiles(root));
    }

    @Test
    void findAndGrep() throws Exception {
        assertEquals(Arrays.asList("logs/2014/app.log", "logs/server.log"), FilesStreamsExample.findBySuffix(root, ".log"));
        assertEquals(Arrays.asList("app.log: WARN disk 91%"), FilesStreamsExample.grep(root, "WARN"));
    }

    @Test
    void missingFileIsACheckedNoSuchFileException() {
        assertThrows(NoSuchFileException.class, () -> FilesStreamsExample.levelCounts(root.resolve("nope.log")));
    }

    @Test
    void bufferedReaderLinesOnAString() {
        assertEquals(Arrays.asList("a", "b"), FilesStreamsExample.nonEmptyLines(" a \n\n b"));
    }
}
