package regression.preview;

import com.tutorials.java26.preview.lazyconstants.LazyConstantsExample;
import com.tutorials.java26.preview.pem.PemExample;
import com.tutorials.java26.preview.primitivepatterns.PrimitivePatternsExample;
import com.tutorials.java26.preview.structuredconcurrency.StructuredConcurrencyExample;
import com.tutorials.java26.preview.vectorapi.VectorApiExample;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import support.Golden;

/**
 * Regression suite for the preview and incubator demos of Java 26. Their golden files
 * ({@code tests/regression/golden/preview-*.txt}) pin the Java 26 shape of each API; when the
 * next release changes a preview, its own folder gets its own files.
 *
 * <p>These demos compile and run only on JDK 26 with {@code --enable-preview}, so this class is
 * verified by CI on JDK 26.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class PreviewGoldenOutputTest {

    @Test
    void lazyConstants() {
        Golden.assertMatches("preview-lazyconstants", Golden.capture(LazyConstantsExample::demo));
    }

    @Test
    void pem() {
        Golden.assertMatches("preview-pem", Golden.capture(PemExample::demo));
    }

    @Test
    void structuredConcurrency() {
        Golden.assertMatches("preview-structuredconcurrency", Golden.capture(StructuredConcurrencyExample::demo));
    }

    @Test
    void primitivePatterns() {
        Golden.assertMatches("preview-primitivepatterns", Golden.capture(PrimitivePatternsExample::demo));
    }

    @Test
    void vectorApi() {
        Golden.assertMatches("preview-vectorapi", Golden.capture(VectorApiExample::demo));
    }
}
