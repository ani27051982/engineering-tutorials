package regression;

import static org.junit.jupiter.api.Assertions.assertFalse;

import com.tutorials.java21.emoji.EmojiExample;
import com.tutorials.java21.ffm.ForeignMemoryExample;
import com.tutorials.java21.generationalzgc.GenerationalZgcExample;
import com.tutorials.java21.httpclient.HttpClientCloseExample;
import com.tutorials.java21.instancemain.InstanceMainExample;
import com.tutorials.java21.kem.KemExample;
import com.tutorials.java21.mathclamp.MathClampExample;
import com.tutorials.java21.recordpatterns.RecordPatternsExample;
import com.tutorials.java21.scopedvalues.ScopedValuesExample;
import com.tutorials.java21.sequencedcollections.SequencedCollectionsExample;
import com.tutorials.java21.shuffle.ShuffleExample;
import com.tutorials.java21.stringapis.StringApisExample;
import com.tutorials.java21.stringtemplates.StringTemplatesExample;
import com.tutorials.java21.structuredconcurrency.StructuredConcurrencyExample;
import com.tutorials.java21.switchpatterns.SwitchPatternsExample;
import com.tutorials.java21.unnamed.UnnamedPatternsExample;
import com.tutorials.java21.vectorapi.VectorApiExample;
import com.tutorials.java21.virtualthreads.VirtualThreadsExample;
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
    void emojiExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("emoji", console(EmojiExample::main));
    }

    @Test
    void foreignMemoryExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("foreign-memory", console(ForeignMemoryExample::main));
    }

    @Test
    void httpClientCloseExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("http-client", console(HttpClientCloseExample::main));
    }

    @Test
    void instanceMainExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("instance-main", console(InstanceMainExample::main));
    }

    @Test
    void kemExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("kem", console(KemExample::main));
    }

    @Test
    void mathClampExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("math-clamp", console(MathClampExample::main));
    }

    @Test
    void recordPatternsExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("record-patterns", console(RecordPatternsExample::main));
    }

    @Test
    void scopedValuesExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("scoped-values", console(ScopedValuesExample::main));
    }

    @Test
    void sequencedCollectionsExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("sequenced-collections", console(SequencedCollectionsExample::main));
    }

    @Test
    void shuffleExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("shuffle", console(ShuffleExample::main));
    }

    @Test
    void stringApisExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("string-apis", console(StringApisExample::main));
    }

    @Test
    void stringTemplatesExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("string-templates", console(StringTemplatesExample::main));
    }

    @Test
    void structuredConcurrencyExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("structured-concurrency", console(StructuredConcurrencyExample::main));
    }

    @Test
    void switchPatternsExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("switch-patterns", console(SwitchPatternsExample::main));
    }

    @Test
    void unnamedPatternsExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("unnamed-patterns", console(UnnamedPatternsExample::main));
    }

    @Test
    void vectorApiExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("vector-api", console(VectorApiExample::main));
    }

    @Test
    void virtualThreadsExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("virtual-threads", console(VirtualThreadsExample::main));
    }

    @Test
    void generationalZgcExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("generational-zgc", console(GenerationalZgcExample::main));
    }
}
