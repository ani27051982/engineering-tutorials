package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tutorials.java12.compactnumber.CompactNumberExample;
import com.tutorials.java12.stringapi.StringIndentTransformExample;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.NumberFormat;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import support.Golden;

/**
 * Regression suite, part 2: named tests that pin behaviour which is easy to get wrong or which
 * Java 12 introduced. Each test name says what it guards.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class BehaviourRegressionTest {

    /** The pom's release flag really produced Java 12 class files (major version 56). */
    @Test
    void classFilesTargetJava12() throws Exception {
        try (InputStream in = StringIndentTransformExample.class.getResourceAsStream("StringIndentTransformExample.class");
             DataInputStream data = new DataInputStream(in)) {
            assertEquals(0xCAFEBABE, data.readInt());
            data.readUnsignedShort(); // minor version
            assertEquals(56, data.readUnsignedShort());
        }
    }

    /** indent() always ends with a line terminator, even when the input did not. */
    @Test
    void indentAlwaysAddsTrailingNewline() {
        assertEquals("  x\n", "x".indent(2));
        assertEquals("  x\n", "x\n".indent(2), "but never doubles an existing one");
    }

    /** indent() turns \r\n and \r into \n. */
    @Test
    void indentNormalisesLineEndings() {
        assertEquals("a\nb\n", "a\r\nb\r".indent(0));
    }

    /** A negative indent never removes non-whitespace characters. */
    @Test
    void negativeIndentRemovesOnlyWhitespace() {
        assertEquals("abc\n", " abc".indent(-10));
    }

    /** transform passes the receiver itself to the function. */
    @Test
    void transformAppliesFunctionToReceiver() {
        assertEquals(Integer.valueOf(3), "abc".transform(String::length));
    }

    /** teeing's merger receives both downstream results, also for an empty stream. */
    @Test
    void teeingMergerSeesBothResultsEvenWhenEmpty() {
        assertEquals("0/0", Stream.<Integer>empty().collect(Collectors.teeing(
                Collectors.counting(), Collectors.summingInt(i -> i), (c, s) -> c + "/" + s)));
    }

    /** mismatch returns -1 (not 0) for identical files. */
    @Test
    void mismatchReturnsMinusOneForIdenticalFiles(@TempDir Path dir) throws Exception {
        Path a = Files.writeString(dir.resolve("a"), "same");
        Path b = Files.writeString(dir.resolve("b"), "same");
        assertEquals(-1L, Files.mismatch(a, b));
    }

    /** For a prefix, mismatch is the length of the shorter file. */
    @Test
    void mismatchOfPrefixIsShorterLength(@TempDir Path dir) throws Exception {
        assertEquals(3L, Files.mismatch(Files.writeString(dir.resolve("a"), "abc"), Files.writeString(dir.resolve("b"), "abcdef")));
    }

    /** Compact numbers show no fraction digits unless asked. */
    @Test
    void compactNumberDefaultHasNoFractionDigits() {
        assertEquals("2M", CompactNumberExample.format(1_750_000, NumberFormat.Style.SHORT));
        assertEquals("1.8M", CompactNumberExample.format(1_750_000, 1));
    }

    /** Every number in the demo goes through Locale.US, also the plain "1,000" on the left. */
    @Test
    void compactNumberDemoIgnoresTheDefaultLocale() {
        Locale original = Locale.getDefault();
        Locale.setDefault(Locale.GERMANY); // would print 1.000
        try {
            Golden.assertMatches("compactnumber", Golden.capture(CompactNumberExample::demo));
        } finally {
            Locale.setDefault(original);
        }
    }

    /** exceptionallyCompose flattens the recovery stage (no nested future). */
    @Test
    void exceptionallyComposeFlattensRecoveryStage() {
        CompletableFuture<String> failed = CompletableFuture.failedFuture(new RuntimeException("x"));
        CompletableFuture<String> recovered = failed.exceptionallyCompose(t -> CompletableFuture.completedFuture("ok"));
        assertEquals("ok", recovered.join());
    }

    /** skipNBytes throws at end of stream instead of skipping fewer bytes. */
    @Test
    void skipNBytesThrowsAtEndOfStream() {
        assertThrows(EOFException.class, () -> new ByteArrayInputStream(new byte[2]).skipNBytes(3));
    }

    /** String describes itself as a constant (Constable). */
    @Test
    void stringDescribeConstableIsItself() {
        assertEquals("v", "v".describeConstable().orElseThrow());
        assertEquals("v", "v".resolveConstantDesc(java.lang.invoke.MethodHandles.lookup()));
    }
}
