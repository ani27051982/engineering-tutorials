package regression.preview;

import com.tutorials.java25.preview.pem.PemExample;
import com.tutorials.java25.preview.primitivepatterns.PrimitivePatternsExample;
import com.tutorials.java25.preview.stablevalues.StableValuesExample;
import com.tutorials.java25.preview.structuredconcurrency.StructuredConcurrencyExample;
import com.tutorials.java25.preview.vectorapi.VectorApiExample;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import support.Golden;

/**
 * Regression suite for the preview and incubator demos of Java 25. Their golden files pin the
 * Java 25 shape of the API; when the next release changes a preview, the matching Java 26 folder
 * gets its own files.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class PreviewGoldenOutputTest {

    @Test
    void stableValues() {
        Golden.assertMatches("preview-stablevalues", Golden.capture(StableValuesExample::demo));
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
    void pem() {
        Golden.assertMatches("preview-pem", Golden.capture(PemExample::demo));
    }

    @Test
    void vectorApi() {
        Golden.assertMatches("preview-vectorapi", Golden.capture(VectorApiExample::demo));
    }
}
