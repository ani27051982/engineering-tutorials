package regression;

import static org.junit.jupiter.api.Assertions.assertFalse;

import com.tutorials.java19.collectionsizing.PresizedCollections;
import com.tutorials.java19.futurestate.FutureStates;
import com.tutorials.java19.incubator.structuredconcurrency.StructuredConcurrency;
import com.tutorials.java19.localefactory.LocaleFactory;
import com.tutorials.java19.numerics.BitsAndNumbers;
import com.tutorials.java19.smallapis.SmallApiAdditions;
import com.tutorials.java19.threadapis.ThreadApis;
import com.tutorials.java19.unicodeandconsole.UnicodeAndConsole;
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
    void bitsAndNumbersMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("numerics", console(BitsAndNumbers::main));
    }

    @Test
    void futureStatesMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("futurestate", console(FutureStates::main));
    }

    @Test
    void localeFactoryMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("localefactory", console(LocaleFactory::main));
    }

    @Test
    void presizedCollectionsMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("collectionsizing", console(PresizedCollections::main));
    }

    @Test
    void smallApiAdditionsMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("smallapis", console(SmallApiAdditions::main));
    }

    @Test
    void structuredConcurrencyMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("incubator-structuredconcurrency", console(StructuredConcurrency::main));
    }

    @Test
    void threadApisMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("threadapis", console(ThreadApis::main));
    }

    @Test
    void unicodeAndConsoleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("unicodeandconsole", console(UnicodeAndConsole::main));
    }
}
