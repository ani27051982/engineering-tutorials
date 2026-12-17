package regression.preview;

import com.tutorials.java24.preview.flexibleconstructors.FlexibleConstructorsExample;
import com.tutorials.java24.preview.kdf.KeyDerivationExample;
import com.tutorials.java24.preview.moduleimports.ModuleImportsExample;
import com.tutorials.java24.preview.primitivepatterns.PrimitivePatternsExample;
import com.tutorials.java24.preview.scopedvalues.ScopedValuesExample;
import com.tutorials.java24.preview.simplesourcefiles.SimpleSourceFilesExample;
import com.tutorials.java24.preview.structuredconcurrency.StructuredConcurrencyExample;
import com.tutorials.java24.preview.vectorapi.VectorApiExample;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import support.Golden;

/**
 * Regression suite for the preview and incubator demos of Java 24. Their golden files
 * ({@code tests/regression/golden/preview-*.txt}) pin the Java 24 shape of each API; when the next
 * release changes a preview, the java-25 folder has its own files.
 *
 * <p>These demos compile and run only on JDK 24 with {@code --enable-preview}, so this class is
 * verified by CI on JDK 24.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class PreviewGoldenOutputTest {

    @Test
    void keyDerivation() {
        Golden.assertMatches("preview-kdf", Golden.capture(KeyDerivationExample::demo));
    }

    @Test
    void scopedValues() {
        Golden.assertMatches("preview-scopedvalues", Golden.capture(ScopedValuesExample::demo));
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
    void flexibleConstructors() {
        Golden.assertMatches("preview-flexibleconstructors", Golden.capture(FlexibleConstructorsExample::demo));
    }

    @Test
    void moduleImports() {
        Golden.assertMatches("preview-moduleimports", Golden.capture(ModuleImportsExample::demo));
    }

    @Test
    void simpleSourceFiles() {
        Golden.assertMatches("preview-simplesourcefiles", Golden.capture(SimpleSourceFilesExample::demo));
    }

    @Test
    void vectorApi() {
        Golden.assertMatches("preview-vectorapi", Golden.capture(VectorApiExample::demo));
    }
}
