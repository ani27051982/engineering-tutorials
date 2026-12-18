package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java18.utf8default.Utf8ByDefault;
import java.io.UncheckedIOException;
import java.nio.charset.Charset;
import java.nio.charset.IllegalCharsetNameException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Unit tests for {@link Utf8ByDefault} (JEP 400): default charset, charset-less I/O and the two
 * small Java 18 charset APIs, including their edge and error cases.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class Utf8ByDefaultTest {

    @Test
    void defaultCharsetIsUtf8() {
        assertEquals(StandardCharsets.UTF_8, Utf8ByDefault.defaultCharset());
    }

    @Test
    void fileEncodingPropertyIsUtf8() {
        assertEquals("UTF-8", Utf8ByDefault.fileEncoding());
    }

    @Test
    void nativeEncodingIsStillReported() {
        // Its value depends on the machine; it only has to exist.
        assertNotNull(Utf8ByDefault.nativeEncoding());
    }

    @Test
    void fileWriterAndFileReaderWithoutCharsetRoundTripNonAscii(@TempDir Path dir) {
        Path file = dir.resolve("text.txt");
        assertEquals(Utf8ByDefault.SAMPLE, Utf8ByDefault.roundTripWithoutCharset(file, Utf8ByDefault.SAMPLE));
        assertTrue(Utf8ByDefault.fileIsUtf8(file, Utf8ByDefault.SAMPLE));
    }

    @Test
    void emptyTextRoundTrips(@TempDir Path dir) {
        assertEquals("", Utf8ByDefault.roundTripWithoutCharset(dir.resolve("empty.txt"), ""));
    }

    @Test
    void getBytesWithoutArgumentUsesUtf8() {
        // "é" is 1 char but 2 bytes in UTF-8 (it would be 1 byte in Latin-1 or windows-1252).
        assertEquals(2, Utf8ByDefault.defaultEncodedLength("é"));
        assertEquals(Utf8ByDefault.SAMPLE.getBytes(StandardCharsets.UTF_8).length,
                Utf8ByDefault.defaultEncodedLength(Utf8ByDefault.SAMPLE));
    }

    @Test
    void newPrintStreamReportsUtf8Charset() {
        assertEquals(StandardCharsets.UTF_8, Utf8ByDefault.charsetOfNewPrintStream());
    }

    @Test
    void forNameWithFallbackFindsKnownAliases() {
        assertEquals(StandardCharsets.UTF_8, Utf8ByDefault.lookupOrFallback("utf8", StandardCharsets.US_ASCII));
    }

    @Test
    void forNameWithFallbackReturnsFallbackForUnknownName() {
        Charset fallback = StandardCharsets.ISO_8859_1;
        assertEquals(fallback, Utf8ByDefault.lookupOrFallback("x-unknown-charset", fallback));
    }

    @Test
    void forNameWithNullFallbackReturnsNullForUnknownName() {
        assertNull(Utf8ByDefault.lookupOrFallback("x-unknown-charset", null));
    }

    @Test
    void forNameWithFallbackAlsoCoversIllegalNames() {
        // A space is not allowed in a charset name; the one-argument forName would throw
        // IllegalCharsetNameException, the fallback overload returns the fallback instead.
        assertThrows(IllegalCharsetNameException.class, () -> Charset.forName("not a name"));
        assertEquals(StandardCharsets.UTF_16, Utf8ByDefault.lookupOrFallback("not a name", StandardCharsets.UTF_16));
    }

    @Test
    void forNameWithFallbackRejectsNullName() {
        assertThrows(IllegalArgumentException.class, () -> Utf8ByDefault.lookupOrFallback(null, StandardCharsets.UTF_8));
    }

    /** Writing into a folder that does not exist is reported as UncheckedIOException. */
    @Test
    void roundTripIntoAMissingFolderFails(@TempDir Path dir) {
        assertThrows(UncheckedIOException.class,
                () -> Utf8ByDefault.roundTripWithoutCharset(dir.resolve("missing").resolve("t.txt"), "x"));
    }

    /** A file that does not exist cannot be checked for its encoding. */
    @Test
    void checkingAMissingFileFails(@TempDir Path dir) {
        assertThrows(UncheckedIOException.class, () -> Utf8ByDefault.fileIsUtf8(dir.resolve("absent.txt"), "x"));
    }
}
