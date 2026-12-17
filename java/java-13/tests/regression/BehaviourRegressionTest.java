package regression;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java13.bytebuffer.ByteBufferBulkExample;
import com.tutorials.java13.reiwa.ReiwaEraExample;
import com.tutorials.java13.socket.LegacySocketExample;
import com.tutorials.java13.textblockapi.TextBlockStringMethodsExample;
import com.tutorials.java13.xml.NamespaceAwareXmlExample;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.chrono.JapaneseEra;
import java.util.List;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import support.InMemoryCompiler;

/**
 * Regression suite, part 2: named tests that pin behaviour which is easy to break, or which
 * Java 13 introduced or changed. Each test name says what it guards.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class BehaviourRegressionTest {

    /** Absolute bulk get (new in 13) must never move the buffer's position. */
    @Test
    void absoluteBulkGetLeavesPositionUnchanged() {
        ByteBuffer buffer = ByteBuffer.wrap("abcdef".getBytes(StandardCharsets.US_ASCII));
        buffer.position(2);
        ByteBufferBulkExample.readAt(buffer, 0, 3);
        assertEquals(2, buffer.position());
    }

    /** slice(index, length) ignores the position and shares content with the original buffer. */
    @Test
    void sliceWithIndexSharesContentAndIgnoresPosition() {
        ByteBuffer buffer = ByteBuffer.wrap("abcdef".getBytes(StandardCharsets.US_ASCII));
        buffer.position(5);
        ByteBuffer slice = ByteBufferBulkExample.view(buffer, 1, 2);
        slice.put(0, (byte) 'X');
        assertArrayEquals("aXcdef".getBytes(StandardCharsets.US_ASCII), buffer.array());
        assertEquals(2, slice.capacity());
    }

    /**
     * Java 13 added {@code newFileSystem(Path, Map)} next to {@code newFileSystem(Path, ClassLoader)},
     * so the old idiom {@code newFileSystem(path, null)} became an ambiguous call: a documented
     * source incompatibility of this release.
     */
    @Test
    void newFileSystemWithNullSecondArgumentIsAmbiguousSinceJava13() {
        String source = "import java.nio.file.*;\n"
                + "public class Snippet { void f(Path p) throws Exception { FileSystems.newFileSystem(p, null); } }";
        List<String> errors = InMemoryCompiler.errors("Snippet", source);
        assertTrue(errors.stream().anyMatch(e -> e.contains("ambiguous")), errors.toString());
    }

    /** Opening a missing zip without {"create": "true"} fails and does not create the file. */
    @Test
    void newFileSystemDoesNotCreateAMissingZip(@TempDir Path dir) {
        Path missing = dir.resolve("missing.zip");
        // The exception type changed over releases (FileSystemNotFoundException, later
        // NoSuchFileException), so only "it fails" is pinned.
        assertThrows(Exception.class, () -> FileSystems.newFileSystem(missing).close());
        assertFalse(Files.exists(missing));
    }

    /** newInstance() is still NOT namespace aware: the new factories did not change its default. */
    @Test
    void plainDocumentBuilderFactoryIsStillNotNamespaceAware() {
        assertFalse(DocumentBuilderFactory.newInstance().isNamespaceAware());
        assertTrue(DocumentBuilderFactory.newDefaultNSInstance().isNamespaceAware());
    }

    /** Without namespace awareness the lookup by namespace silently finds nothing. */
    @Test
    void namespaceLookupFindsNothingWithoutNamespaceAwareness() throws Exception {
        assertEquals(0, NamespaceAwareXmlExample.countItemsByNamespace(
                NamespaceAwareXmlExample.parse(DocumentBuilderFactory.newInstance(), NamespaceAwareXmlExample.SAMPLE)));
    }

    /** translateEscapes rejects unknown escapes instead of passing them through. */
    @Test
    void translateEscapesRejectsUnknownEscape() {
        assertThrows(IllegalArgumentException.class, () -> TextBlockStringMethodsExample.translateEscapes("\\q"));
    }

    /** stripIndent also removes trailing white space and normalises line endings to \n. */
    @Test
    void stripIndentRemovesTrailingSpaceAndNormalisesLineEndings() {
        assertEquals("a\n b", TextBlockStringMethodsExample.stripIndent("  a   \r\n   b"));
    }

    /**
     * The text-block rule: a blank LAST line counts when finding the common indentation. After a
     * final "\n" the last line is empty (zero indentation), so nothing is stripped at all.
     */
    @Test
    void stripIndentCountsABlankLastLine() {
        assertEquals("  a\n   b\n", TextBlockStringMethodsExample.stripIndent("  a\n   b\n"));
        assertEquals("a\n b\n", TextBlockStringMethodsExample.stripIndent("  a\n   b\n  "));
    }

    /** formatted(args) is exactly String.format(this, args) (default locale for both). */
    @Test
    void formattedMatchesStringFormat() {
        assertEquals(String.format("%05d|%s", 42, "x"), TextBlockStringMethodsExample.formatted("%05d|%s", 42, "x"));
    }

    /** Reiwa starts on 1 May 2019; the day before is the last day of Heisei. */
    @Test
    void reiwaStartsOnFirstMay2019() {
        assertEquals(JapaneseEra.HEISEI, ReiwaEraExample.eraOf(LocalDate.of(2019, 4, 30)));
        assertEquals(JapaneseEra.REIWA, ReiwaEraExample.eraOf(LocalDate.of(2019, 5, 1)));
        assertEquals(1, ReiwaEraExample.yearOfEra(LocalDate.of(2019, 5, 1)));
    }

    /** U+32FF, the Reiwa square character, is defined since Unicode 12.1 (Java 13). */
    @Test
    void squareEraNameReiwaIsDefined() {
        assertTrue(Character.isDefined(ReiwaEraExample.SQUARE_ERA_NAME_REIWA));
    }

    /** The new socket implementation still honours SO_TIMEOUT with SocketTimeoutException. */
    @Test
    void socketReadTimeoutStillThrowsSocketTimeoutException() {
        assertEquals("SocketTimeoutException", LegacySocketExample.readWithTimeout(50));
    }
}
