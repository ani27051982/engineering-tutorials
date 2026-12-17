package regression;

import com.tutorials.java12.collectors.TeeingExample;
import com.tutorials.java12.compactnumber.CompactNumberExample;
import com.tutorials.java12.completablefuture.ExceptionallyExample;
import com.tutorials.java12.constants.ConstantsApiExample;
import com.tutorials.java12.files.FilesMismatchExample;
import com.tutorials.java12.iostreams.SkipNBytesExample;
import com.tutorials.java12.jvm.JvmFeaturesExample;
import com.tutorials.java12.stringapi.StringIndentTransformExample;
import com.tutorials.java12.unicode.Unicode11Example;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import support.Golden;

/**
 * Regression suite, part 1: every standard (non-preview) demo's printed walkthrough must match its
 * golden file, so a change in behaviour (ours or the JDK's) shows up as a readable diff. The
 * preview demo has its own class, {@link PreviewGoldenOutputTest}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class GoldenOutputTest {

    /** String.indent / transform. */
    @Test
    void stringApi() {
        Golden.assertMatches("stringapi", Golden.capture(StringIndentTransformExample::demo));
    }

    /** Collectors.teeing. */
    @Test
    void teeing() {
        Golden.assertMatches("teeing", Golden.capture(TeeingExample::demo));
    }

    /** Files.mismatch. */
    @Test
    void filesMismatch() {
        Golden.assertMatches("filesmismatch", Golden.capture(FilesMismatchExample::demo));
    }

    /** Compact number formatting. */
    @Test
    void compactNumber() {
        Golden.assertMatches("compactnumber", Golden.capture(CompactNumberExample::demo));
    }

    /** CompletableFuture recovery methods. */
    @Test
    void exceptionally() {
        Golden.assertMatches("exceptionally", Golden.capture(ExceptionallyExample::demo));
    }

    /** JVM constants API. */
    @Test
    void constants() {
        Golden.assertMatches("constants", Golden.capture(ConstantsApiExample::demo));
    }

    /** InputStream.skipNBytes. */
    @Test
    void skipNBytes() {
        Golden.assertMatches("skipnbytes", Golden.capture(SkipNBytesExample::demo));
    }

    /** Unicode 11. */
    @Test
    void unicode() {
        Golden.assertMatches("unicode", Golden.capture(Unicode11Example::demo));
    }

    /** Shenandoah / CDS / G1 flags (starts child JVMs). */
    @Test
    void jvm() {
        Golden.assertMatches("jvm", Golden.capture(JvmFeaturesExample::demo));
    }
}
