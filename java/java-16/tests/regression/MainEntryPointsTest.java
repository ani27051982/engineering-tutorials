package regression;

import static org.junit.jupiter.api.Assertions.assertFalse;

import com.tutorials.java16.dayperiods.DayPeriodsExample;
import com.tutorials.java16.encapsulation.EncapsulationExample;
import com.tutorials.java16.httpclient.HttpClientExample;
import com.tutorials.java16.jvmchanges.JvmChangesExample;
import com.tutorials.java16.patternmatching.PatternMatchingExample;
import com.tutorials.java16.proxies.ProxiesExample;
import com.tutorials.java16.records.RecordsExample;
import com.tutorials.java16.sealedclasses.SealedClassesExample;
import com.tutorials.java16.smallapis.SmallApisExample;
import com.tutorials.java16.streams.StreamsExample;
import com.tutorials.java16.unixsockets.UnixSocketsExample;
import com.tutorials.java16.valuebased.ValueBasedExample;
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
    void dayPeriodsExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("dayperiods", console(DayPeriodsExample::main));
    }

    @Test
    void encapsulationExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("encapsulation", console(EncapsulationExample::main));
    }

    @Test
    void httpClientExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("httpclient", console(HttpClientExample::main));
    }

    @Test
    void jvmChangesExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("jvmchanges", console(JvmChangesExample::main));
    }

    @Test
    void patternMatchingExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("patternmatching", console(PatternMatchingExample::main));
    }

    @Test
    void proxiesExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("proxies", console(ProxiesExample::main));
    }

    @Test
    void recordsExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("records", console(RecordsExample::main));
    }

    @Test
    void sealedClassesExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("sealedclasses", console(SealedClassesExample::main));
    }

    @Test
    void smallApisExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("smallapis", console(SmallApisExample::main));
    }

    @Test
    void streamsExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("streams", console(StreamsExample::main));
    }

    @Test
    void unixSocketsExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("unixsockets", console(UnixSocketsExample::main));
    }

    @Test
    void valueBasedExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("valuebased", console(ValueBasedExample::main));
    }
}
