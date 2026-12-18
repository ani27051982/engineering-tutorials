package regression;

import static org.junit.jupiter.api.Assertions.assertFalse;

import com.tutorials.java14.currency.AccountingCurrencyExample;
import com.tutorials.java14.helpfulnpe.HelpfulNullPointerExample;
import com.tutorials.java14.iostreams.PrintStreamWriteBytesExample;
import com.tutorials.java14.jfrstreaming.EventStreamingExample;
import com.tutorials.java14.jvm.JvmFeaturesExample;
import com.tutorials.java14.patternmatching.InstanceofPatternExample;
import com.tutorials.java14.records.RecordsExample;
import com.tutorials.java14.removals.RemovalsExample;
import com.tutorials.java14.serial.SerialAnnotationExample;
import com.tutorials.java14.switchexpressions.SwitchExpressionsExample;
import com.tutorials.java14.textblocks.TextBlocksSecondPreviewExample;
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
    void accountingCurrencyExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("currency", console(AccountingCurrencyExample::main));
    }

    @Test
    void eventStreamingExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("jfrstreaming", console(EventStreamingExample::main));
    }

    @Test
    void helpfulNullPointerExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("helpfulnpe", console(HelpfulNullPointerExample::main));
    }

    @Test
    void instanceofPatternExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("patternmatching", console(InstanceofPatternExample::main));
    }

    @Test
    void jvmFeaturesExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("jvm", console(JvmFeaturesExample::main));
    }

    @Test
    void printStreamWriteBytesExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("iostreams", console(PrintStreamWriteBytesExample::main));
    }

    @Test
    void recordsExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("records", console(RecordsExample::main));
    }

    @Test
    void removalsExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("removals", console(RemovalsExample::main));
    }

    @Test
    void serialAnnotationExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("serial", console(SerialAnnotationExample::main));
    }

    @Test
    void switchExpressionsExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("switchexpressions", console(SwitchExpressionsExample::main));
    }

    @Test
    void textBlocksSecondPreviewExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("textblocks", console(TextBlocksSecondPreviewExample::main));
    }
}
