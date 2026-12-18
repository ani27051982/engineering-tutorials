package regression;

import static org.junit.jupiter.api.Assertions.assertFalse;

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
import com.tutorials.java25.preview.pem.PemExample;
import com.tutorials.java25.preview.primitivepatterns.PrimitivePatternsExample;
import com.tutorials.java25.preview.stablevalues.StableValuesExample;
import com.tutorials.java25.preview.structuredconcurrency.StructuredConcurrencyExample;
import com.tutorials.java25.preview.vectorapi.VectorApiExample;
import com.tutorials.java25.scopedvalues.ScopedValuesExample;
import com.tutorials.java25.securityapis.ShakeDigestExample;
import com.tutorials.java25.zipapis.InflaterDeflaterExample;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.io.UnsupportedEncodingException;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import support.Golden;

/**
 * Every example's {@code main} prints exactly its walkthrough: the console output of
 * {@code main(new String[0])} is compared with the same golden file as the demo itself.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class MainEntryPointsTest {

    /** A {@code main} method, as a method reference. */
    private interface Main {
        void run(String[] args) throws Exception;
    }

    /** Runs {@code main} with no arguments and returns everything it printed on System.out. */
    private static String console(Main main) throws Exception {
        PrintStream original = System.out;
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        PrintStream capture;
        try {
            capture = new PrintStream(bytes, true, "UTF-8");
        } catch (UnsupportedEncodingException impossible) {
            throw new IllegalStateException(impossible);
        }
        System.setOut(capture);
        try {
            main.run(new String[0]);
        } finally {
            System.setOut(original);
            capture.close();
        }
        String printed = new String(bytes.toByteArray(), StandardCharsets.UTF_8).replace("\r\n", "\n");
        assertFalse(printed.isEmpty(), "main printed nothing");
        return printed;
    }

    @Test
    void compactSourceFilesExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("compactsource", console(CompactSourceFilesExample::main));
    }

    @Test
    void exactArithmeticExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("mathapis", console(ExactArithmeticExample::main));
    }

    @Test
    void flexibleConstructorsExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("flexibleconstructors", console(FlexibleConstructorsExample::main));
    }

    @Test
    void forkJoinSchedulingExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("forkjoin", console(ForkJoinSchedulingExample::main));
    }

    @Test
    void httpClientApisExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("httpclient", console(HttpClientApisExample::main));
    }

    @Test
    void inflaterDeflaterExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("zipapis", console(InflaterDeflaterExample::main));
    }

    @Test
    void jvmFeaturesExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("jvmfeatures", console(JvmFeaturesExample::main));
    }

    @Test
    void keyDerivationExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("kdf", console(KeyDerivationExample::main));
    }

    @Test
    void methodTimingExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("jfr", console(MethodTimingExample::main));
    }

    @Test
    void moduleImportsExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("moduleimports", console(ModuleImportsExample::main));
    }

    @Test
    void pemExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("preview-pem", console(PemExample::main));
    }

    @Test
    void primitivePatternsExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("preview-primitivepatterns", console(PrimitivePatternsExample::main));
    }

    @Test
    void readerApisExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("ioapis", console(ReaderApisExample::main));
    }

    @Test
    void scopedValuesExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("scopedvalues", console(ScopedValuesExample::main));
    }

    @Test
    void shakeDigestExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("securityapis", console(ShakeDigestExample::main));
    }

    @Test
    void stableValuesExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("preview-stablevalues", console(StableValuesExample::main));
    }

    @Test
    void structuredConcurrencyExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("preview-structuredconcurrency", console(StructuredConcurrencyExample::main));
    }

    @Test
    void vectorApiExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("preview-vectorapi", console(VectorApiExample::main));
    }

    @Test
    void aotCacheExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("aotcache", console(AotCacheExample::main));
    }
}
