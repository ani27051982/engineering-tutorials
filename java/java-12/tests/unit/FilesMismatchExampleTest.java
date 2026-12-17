package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tutorials.java12.files.FilesMismatchExample;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Unit tests for {@link FilesMismatchExample}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class FilesMismatchExampleTest {

    @TempDir
    Path dir;

    /** Writes raw bytes (given as small ints for readability) to a file in the temp dir. */
    private Path file(String name, int... values) throws Exception {
        byte[] bytes = new byte[values.length];
        for (int i = 0; i < values.length; i++) {
            bytes[i] = (byte) values[i];
        }
        return Files.write(dir.resolve(name), bytes);
    }

    /** Identical content (and empty files) give -1. */
    @Test
    void identical() throws Exception {
        assertEquals(-1L, FilesMismatchExample.mismatch(file("a", 1, 2, 3), file("b", 1, 2, 3)));
        assertEquals(-1L, FilesMismatchExample.mismatch(file("e1"), file("e2")));
    }

    /** First differing byte index. */
    @Test
    void firstDifference() throws Exception {
        assertEquals(0L, FilesMismatchExample.mismatch(file("a", 9, 2), file("b", 1, 2)));
        assertEquals(2L, FilesMismatchExample.mismatch(file("c", 1, 2, 3), file("d", 1, 2, 4)));
    }

    /** A prefix differs at the length of the shorter file, in both argument orders. */
    @Test
    void prefix() throws Exception {
        Path shorter = file("s", 1, 2);
        Path longer = file("l", 1, 2, 3, 4);
        assertEquals(2L, FilesMismatchExample.mismatch(shorter, longer));
        assertEquals(2L, FilesMismatchExample.mismatch(longer, shorter));
        assertEquals(0L, FilesMismatchExample.mismatch(file("empty"), longer));
    }

    /** Same path is identical; missing file throws. */
    @Test
    void samePathAndMissing() throws Exception {
        Path a = file("x", 5);
        assertEquals(-1L, FilesMismatchExample.mismatch(a, a));
        assertThrows(NoSuchFileException.class, () -> FilesMismatchExample.mismatch(a, dir.resolve("nope")));
    }

    /** The readable summary. */
    @Test
    void compareText() throws Exception {
        assertEquals("p and q differ at byte 1", FilesMismatchExample.compare(file("p", 1, 2), file("q", 1, 3)));
        assertEquals("p and p2 are identical", FilesMismatchExample.compare(dir.resolve("p"), file("p2", 1, 2)));
    }
}
