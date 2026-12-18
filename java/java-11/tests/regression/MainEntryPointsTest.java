package regression;

import static org.junit.jupiter.api.Assertions.assertFalse;

import com.tutorials.java11.files.FilesExample;
import com.tutorials.java11.functional.FunctionalAdditionsExample;
import com.tutorials.java11.httpclient.HttpClientExample;
import com.tutorials.java11.iostreams.NullStreamsExample;
import com.tutorials.java11.jfr.FlightRecorderExample;
import com.tutorials.java11.jvm.GarbageCollectorsExample;
import com.tutorials.java11.lambdavar.LambdaVarExample;
import com.tutorials.java11.nestmates.NestmatesExample;
import com.tutorials.java11.removals.RemovalsExample;
import com.tutorials.java11.security.ModernCryptoExample;
import com.tutorials.java11.sourcelaunch.SourceLaunchExample;
import com.tutorials.java11.stringapi.StringApiExample;
import com.tutorials.java11.timeunit.TimeUnitExample;
import com.tutorials.java11.unicode.Unicode10Example;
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
    void filesExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("files", console(FilesExample::main));
    }

    @Test
    void flightRecorderExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("jfr", console(FlightRecorderExample::main));
    }

    @Test
    void functionalAdditionsExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("functional", console(FunctionalAdditionsExample::main));
    }

    @Test
    void garbageCollectorsExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("gc", console(GarbageCollectorsExample::main));
    }

    @Test
    void httpClientExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("httpclient", console(HttpClientExample::main));
    }

    @Test
    void lambdaVarExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("lambdavar", console(LambdaVarExample::main));
    }

    @Test
    void modernCryptoExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("security", console(ModernCryptoExample::main));
    }

    @Test
    void nestmatesExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("nestmates", console(NestmatesExample::main));
    }

    @Test
    void nullStreamsExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("iostreams", console(NullStreamsExample::main));
    }

    @Test
    void removalsExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("removals", console(RemovalsExample::main));
    }

    @Test
    void sourceLaunchExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("sourcelaunch", console(SourceLaunchExample::main));
    }

    @Test
    void stringApiExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("stringapi", console(StringApiExample::main));
    }

    @Test
    void timeUnitExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("timeunit", console(TimeUnitExample::main));
    }

    @Test
    void unicode10ExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("unicode", console(Unicode10Example::main));
    }
}
