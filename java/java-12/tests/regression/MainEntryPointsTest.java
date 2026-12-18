package regression;

import static org.junit.jupiter.api.Assertions.assertFalse;

import com.tutorials.java12.collectors.TeeingExample;
import com.tutorials.java12.compactnumber.CompactNumberExample;
import com.tutorials.java12.completablefuture.ExceptionallyExample;
import com.tutorials.java12.constants.ConstantsApiExample;
import com.tutorials.java12.files.FilesMismatchExample;
import com.tutorials.java12.iostreams.SkipNBytesExample;
import com.tutorials.java12.jvm.JvmFeaturesExample;
import com.tutorials.java12.stringapi.StringIndentTransformExample;
import com.tutorials.java12.switchexpressions.SwitchExpressionsExample;
import com.tutorials.java12.unicode.Unicode11Example;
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
    void compactNumberExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("compactnumber", console(CompactNumberExample::main));
    }

    @Test
    void constantsApiExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("constants", console(ConstantsApiExample::main));
    }

    @Test
    void exceptionallyExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("exceptionally", console(ExceptionallyExample::main));
    }

    @Test
    void filesMismatchExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("filesmismatch", console(FilesMismatchExample::main));
    }

    @Test
    void jvmFeaturesExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("jvm", console(JvmFeaturesExample::main));
    }

    @Test
    void skipNBytesExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("skipnbytes", console(SkipNBytesExample::main));
    }

    @Test
    void stringIndentTransformExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("stringapi", console(StringIndentTransformExample::main));
    }

    @Test
    void switchExpressionsExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("switchexpressions", console(SwitchExpressionsExample::main));
    }

    @Test
    void teeingExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("teeing", console(TeeingExample::main));
    }

    @Test
    void unicode11ExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("unicode", console(Unicode11Example::main));
    }
}
