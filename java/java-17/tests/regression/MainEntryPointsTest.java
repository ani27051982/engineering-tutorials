package regression;

import static org.junit.jupiter.api.Assertions.assertFalse;

import com.tutorials.java17.deserializationfilters.DeserializationFiltersExample;
import com.tutorials.java17.encapsulation.EncapsulationExample;
import com.tutorials.java17.floatingpoint.StrictFloatingPointExample;
import com.tutorials.java17.hexformat.HexFormatExample;
import com.tutorials.java17.instantsource.InstantSourceExample;
import com.tutorials.java17.jvmchanges.JvmChangesExample;
import com.tutorials.java17.patternswitch.PatternSwitchExample;
import com.tutorials.java17.randomgenerator.RandomGeneratorExample;
import com.tutorials.java17.sealedclasses.SealedClassesExample;
import com.tutorials.java17.smallapis.SmallApisExample;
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
    void deserializationFiltersExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("deserializationfilters", console(DeserializationFiltersExample::main));
    }

    @Test
    void encapsulationExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("encapsulation", console(EncapsulationExample::main));
    }

    @Test
    void hexFormatExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("hexformat", console(HexFormatExample::main));
    }

    @Test
    void instantSourceExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("instantsource", console(InstantSourceExample::main));
    }

    @Test
    void jvmChangesExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("jvmchanges", console(JvmChangesExample::main));
    }

    @Test
    void patternSwitchExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("patternswitch", console(PatternSwitchExample::main));
    }

    @Test
    void randomGeneratorExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("randomgenerator", console(RandomGeneratorExample::main));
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
    void strictFloatingPointExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("floatingpoint", console(StrictFloatingPointExample::main));
    }
}
