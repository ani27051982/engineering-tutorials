package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java13.zipfs.ZipFileSystemExample;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipFile;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Unit tests for {@link ZipFileSystemExample}: create, list, read, update and errors.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ZipFileSystemExampleTest {

    @TempDir
    Path dir;

    /** A created archive is a real zip file that java.util.zip can read too. */
    @Test
    void createWritesARealZip() throws Exception {
        Path zip = ZipFileSystemExample.create(dir.resolve("a.zip"), Map.of("x.txt", "hello", "d/y.txt", "yy"));
        assertTrue(Files.size(zip) > 0);
        try (ZipFile zipFile = new ZipFile(zip.toFile())) {
            assertTrue(zipFile.getEntry("x.txt") != null);
            assertTrue(zipFile.getEntry("d/y.txt") != null);
        }
    }

    /** Listing is sorted and shows sizes. */
    @Test
    void list() {
        Path zip = ZipFileSystemExample.create(dir.resolve("b.zip"), Map.of("b.txt", "22", "a.txt", "1"));
        assertEquals(List.of("/a.txt (1 bytes)", "/b.txt (2 bytes)"), ZipFileSystemExample.list(zip));
    }

    /** Reading and replacing an entry. */
    @Test
    void readAndPut() throws Exception {
        Path zip = ZipFileSystemExample.create(dir.resolve("c.zip"), Map.of("note.txt", "v1"));
        assertEquals("v1", ZipFileSystemExample.read(zip, "note.txt"));
        ZipFileSystemExample.put(zip, "note.txt", "v2");
        ZipFileSystemExample.put(zip, "new.txt", "n");
        assertEquals("v2", ZipFileSystemExample.read(zip, "note.txt"));
        assertEquals("n", ZipFileSystemExample.read(zip, "new.txt"));
    }

    /** A missing entry is NoSuchFileException. */
    @Test
    void missingEntry() {
        Path zip = ZipFileSystemExample.create(dir.resolve("d.zip"), Map.of("a", "a"));
        assertThrows(NoSuchFileException.class, () -> ZipFileSystemExample.read(zip, "b"));
    }

    /** An empty archive lists nothing. */
    @Test
    void emptyArchive() {
        assertEquals(List.of(), ZipFileSystemExample.list(ZipFileSystemExample.create(dir.resolve("e.zip"), Map.of())));
    }

    /** I/O failures surface as UncheckedIOException: no parent folder, or a .zip file that is not a zip archive. */
    @Test
    void ioFailuresAreUnchecked(@TempDir Path dir) throws Exception {
        assertThrows(UncheckedIOException.class,
                () -> ZipFileSystemExample.create(dir.resolve("no-such-folder").resolve("a.zip"), Map.of("a", "b")));
        Path broken = Files.writeString(dir.resolve("broken.zip"), "not a zip archive");
        assertThrows(UncheckedIOException.class, () -> ZipFileSystemExample.list(broken));
    }
}
