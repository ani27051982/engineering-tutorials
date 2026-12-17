package regression;

import com.tutorials.java25.aotcache.AotCacheExample;
import com.tutorials.java25.compactsource.CompactSourceFilesExample;
import com.tutorials.java25.flexibleconstructors.FlexibleConstructorsExample;
import com.tutorials.java25.forkjoin.ForkJoinSchedulingExample;
import com.tutorials.java25.httpclient.HttpClientApisExample;
import com.tutorials.java25.ioapis.ReaderApisExample;
import com.tutorials.java25.jfr.MethodTimingExample;
import com.tutorials.java25.jvmfeatures.JvmFeaturesExample;
import com.tutorials.java25.kdf.KeyDerivationExample;
import com.tutorials.java25.mathapis.ExactArithmeticExample;
import com.tutorials.java25.moduleimports.ModuleImportsExample;
import com.tutorials.java25.scopedvalues.ScopedValuesExample;
import com.tutorials.java25.securityapis.ShakeDigestExample;
import com.tutorials.java25.zipapis.InflaterDeflaterExample;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import support.Golden;

/**
 * Regression suite, part 1: every standard (non-preview) demo's printed walkthrough must match
 * its golden file, so a change in behaviour (ours or the JDK's) shows up as a readable diff.
 * Preview demos have their own class in {@code regression.preview}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class GoldenOutputTest {

    @Test
    void compactSourceFiles() {
        Golden.assertMatches("compactsource", Golden.capture(CompactSourceFilesExample::demo));
    }

    @Test
    void moduleImports() {
        Golden.assertMatches("moduleimports", Golden.capture(ModuleImportsExample::demo));
    }

    @Test
    void flexibleConstructors() {
        Golden.assertMatches("flexibleconstructors", Golden.capture(FlexibleConstructorsExample::demo));
    }

    @Test
    void scopedValues() {
        Golden.assertMatches("scopedvalues", Golden.capture(ScopedValuesExample::demo));
    }

    @Test
    void keyDerivation() {
        Golden.assertMatches("kdf", Golden.capture(KeyDerivationExample::demo));
    }

    @Test
    void jfrMethodTiming() {
        Golden.assertMatches("jfr", Golden.capture(MethodTimingExample::demo));
    }

    @Test
    void jvmFeatures() {
        Golden.assertMatches("jvmfeatures", Golden.capture(JvmFeaturesExample::demo));
    }

    @Test
    void aotCache() {
        Golden.assertMatches("aotcache", Golden.capture(AotCacheExample::demo));
    }

    @Test
    void readerApis() {
        Golden.assertMatches("ioapis", Golden.capture(ReaderApisExample::demo));
    }

    @Test
    void exactArithmetic() {
        Golden.assertMatches("mathapis", Golden.capture(ExactArithmeticExample::demo));
    }

    @Test
    void inflaterDeflater() {
        Golden.assertMatches("zipapis", Golden.capture(InflaterDeflaterExample::demo));
    }

    @Test
    void forkJoinScheduling() {
        Golden.assertMatches("forkjoin", Golden.capture(ForkJoinSchedulingExample::demo));
    }

    @Test
    void httpClientApis() {
        Golden.assertMatches("httpclient", Golden.capture(HttpClientApisExample::demo));
    }

    @Test
    void shakeDigests() {
        Golden.assertMatches("securityapis", Golden.capture(ShakeDigestExample::demo));
    }
}
