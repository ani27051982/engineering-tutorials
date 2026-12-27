package regression.preview;

import static org.junit.jupiter.api.Assertions.assertFalse;

import com.tutorials.java20.incubator.scopedvalues.ScopedValues;
import com.tutorials.java20.incubator.structuredconcurrency.StructuredConcurrency;
import com.tutorials.java20.preview.foreign.ForeignMemory;
import com.tutorials.java20.preview.patternswitch.JsonRenderer;
import com.tutorials.java20.preview.recordpatterns.RecordPatterns;
import com.tutorials.java20.preview.virtualthreads.VirtualThreads;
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
    void foreignMemoryMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("preview-foreign", console(ForeignMemory::main));
    }

    @Test
    void jsonRendererMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("preview-patternswitch", console(JsonRenderer::main));
    }

    @Test
    void recordPatternsMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("preview-recordpatterns", console(RecordPatterns::main));
    }

    @Test
    void virtualThreadsMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("preview-virtualthreads", console(VirtualThreads::main));
    }

    @Test
    void scopedValuesMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("incubator-scopedvalues", console(ScopedValues::main));
    }

    @Test
    void structuredConcurrencyMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("incubator-structuredconcurrency", console(StructuredConcurrency::main));
    }
}
