package regression;

import static org.junit.jupiter.api.Assertions.assertFalse;

import com.tutorials.java20.accessflags.AccessFlags;
import com.tutorials.java20.changedbehaviour.ChangedBehaviour;
import com.tutorials.java20.halfprecision.HalfPrecision;
import com.tutorials.java20.incubator.scopedvalues.ScopedValues;
import com.tutorials.java20.incubator.structuredconcurrency.StructuredConcurrency;
import com.tutorials.java20.lossyconversions.LossyConversions;
import com.tutorials.java20.regexnamedgroups.NamedGroups;
import com.tutorials.java20.unicode15.Unicode15;
import com.tutorials.java20.urlfactory.UrlFactory;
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
    void accessFlagsMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("accessflags", console(AccessFlags::main));
    }

    @Test
    void changedBehaviourMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("changedbehaviour", console(ChangedBehaviour::main));
    }

    @Test
    void halfPrecisionMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("halfprecision", console(HalfPrecision::main));
    }

    @Test
    void lossyConversionsMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("lossyconversions", console(LossyConversions::main));
    }

    @Test
    void namedGroupsMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("regexnamedgroups", console(NamedGroups::main));
    }

    @Test
    void scopedValuesMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("incubator-scopedvalues", console(ScopedValues::main));
    }

    @Test
    void structuredConcurrencyMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("incubator-structuredconcurrency", console(StructuredConcurrency::main));
    }

    @Test
    void unicode15MainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("unicode15", console(Unicode15::main));
    }

    @Test
    void urlFactoryMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("urlfactory", console(UrlFactory::main));
    }
}
