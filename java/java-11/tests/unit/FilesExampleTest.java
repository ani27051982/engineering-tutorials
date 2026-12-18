package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tutorials.java11.files.FilesExample;
import java.io.UncheckedIOException;
import java.nio.charset.MalformedInputException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.Paths;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Unit tests for {@link FilesExample}: round trips, append, charsets and the error paths.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class FilesExampleTest {

    /** A fresh temporary directory per test, deleted by JUnit afterwards. */
    @TempDir
    Path dir;

    /** writeString then readString gives the same text back. */
    @Test
    void roundTrip() throws Exception {
        Path file = FilesExample.write(dir.resolve("a.txt"), "line 1\nline 2 ünïcödé\n");
        assertEquals("line 1\nline 2 ünïcödé\n", FilesExample.read(file, StandardCharsets.UTF_8));
    }

    /** write truncates, append adds. */
    @Test
    void writeTruncatesAppendAppends() throws Exception {
        Path file = dir.resolve("b.txt");
        FilesExample.write(file, "long old content");
        FilesExample.write(file, "new");
        FilesExample.append(file, "+more");
        assertEquals("new+more", FilesExample.read(file, StandardCharsets.UTF_8));
    }

    /** append creates a missing file. */
    @Test
    void appendCreatesFile() throws Exception {
        Path file = FilesExample.append(dir.resolve("new.txt"), "x");
        assertEquals("x", Files.readString(file));
    }

    /** readString does not replace bad bytes; it throws. */
    @Test
    void malformedInputThrows() throws Exception {
        Path file = dir.resolve("bad.txt");
        Files.write(file, new byte[] {(byte) 0xC3}); // first half of a 2-byte UTF-8 sequence
        assertThrows(MalformedInputException.class, () -> FilesExample.read(file, StandardCharsets.UTF_8));
    }

    /** A missing file is NoSuchFileException. */
    @Test
    void missingFileThrows() {
        assertThrows(NoSuchFileException.class, () -> FilesExample.read(dir.resolve("absent"), StandardCharsets.UTF_8));
    }

    /** Writing into a missing directory surfaces as UncheckedIOException from the helper. */
    @Test
    void writeIntoMissingDirectoryThrows() {
        assertThrows(UncheckedIOException.class, () -> FilesExample.write(dir.resolve("no/such/dir.txt"), "x"));
    }

    /** Path.of is the same as Paths.get. */
    @Test
    void pathOfEqualsPathsGet() {
        assertEquals(Paths.get("x", "y"), FilesExample.pathOf("x", "y"));
        assertEquals("y", FilesExample.pathOf("x", "y").getFileName().toString());
    }

    /** Appending into a missing directory surfaces as UncheckedIOException from the helper. */
    @Test
    void appendIntoMissingDirectoryThrows() {
        assertThrows(UncheckedIOException.class, () -> FilesExample.append(dir.resolve("no/such/dir.txt"), "x"));
    }
}
