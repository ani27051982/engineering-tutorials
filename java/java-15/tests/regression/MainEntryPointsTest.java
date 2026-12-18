package regression;

import static org.junit.jupiter.api.Assertions.assertFalse;

import com.tutorials.java15.datagramsocket.DatagramSocketExample;
import com.tutorials.java15.eddsa.EdDsaExample;
import com.tutorials.java15.helpfulnpe.HelpfulNpeExample;
import com.tutorials.java15.hiddenclasses.HiddenClassesExample;
import com.tutorials.java15.jvmchanges.JvmChangesExample;
import com.tutorials.java15.patternmatching.PatternMatchingExample;
import com.tutorials.java15.records.RecordsExample;
import com.tutorials.java15.sealedclasses.SealedClassesExample;
import com.tutorials.java15.smallapis.SmallApisExample;
import com.tutorials.java15.stringapi.StringApiExample;
import com.tutorials.java15.textblocks.TextBlocksExample;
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
    void datagramSocketExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("datagramsocket", console(DatagramSocketExample::main));
    }

    @Test
    void edDsaExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("eddsa", console(EdDsaExample::main));
    }

    @Test
    void helpfulNpeExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("helpfulnpe", console(HelpfulNpeExample::main));
    }

    @Test
    void hiddenClassesExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("hiddenclasses", console(HiddenClassesExample::main));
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
    void stringApiExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("stringapi", console(StringApiExample::main));
    }

    @Test
    void textBlocksExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("textblocks", console(TextBlocksExample::main));
    }
}
