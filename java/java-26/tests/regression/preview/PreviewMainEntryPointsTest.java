package regression.preview;

import static org.junit.jupiter.api.Assertions.assertFalse;

import com.tutorials.java26.preview.lazyconstants.LazyConstantsExample;
import com.tutorials.java26.preview.pem.PemExample;
import com.tutorials.java26.preview.primitivepatterns.PrimitivePatternsExample;
import com.tutorials.java26.preview.structuredconcurrency.StructuredConcurrencyExample;
import com.tutorials.java26.preview.vectorapi.VectorApiExample;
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
class PreviewMainEntryPointsTest {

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
    void lazyConstantsExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("preview-lazyconstants", console(LazyConstantsExample::main));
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
    void structuredConcurrencyExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("preview-structuredconcurrency", console(StructuredConcurrencyExample::main));
    }

    @Test
    void vectorApiExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("preview-vectorapi", console(VectorApiExample::main));
    }
}
