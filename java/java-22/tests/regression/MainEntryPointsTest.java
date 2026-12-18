package regression;

import static org.junit.jupiter.api.Assertions.assertFalse;

import com.tutorials.java22.coreapis.CoreApisExample;
import com.tutorials.java22.ffm.ForeignFunctionMemoryExample;
import com.tutorials.java22.listformat.ListFormatExample;
import com.tutorials.java22.multifilelaunch.MultiFileLaunchExample;
import com.tutorials.java22.preview.classfile.ClassFileExample;
import com.tutorials.java22.preview.gatherers.GatherersExample;
import com.tutorials.java22.preview.implicitclasses.ImplicitClassesExample;
import com.tutorials.java22.preview.scopedvalues.ScopedValuesExample;
import com.tutorials.java22.preview.statementsbeforesuper.StatementsBeforeSuperExample;
import com.tutorials.java22.preview.stringtemplates.StringTemplatesExample;
import com.tutorials.java22.preview.structuredconcurrency.StructuredConcurrencyExample;
import com.tutorials.java22.unnamedvariables.UnnamedVariablesExample;
import com.tutorials.java22.vectorapi.VectorApiExample;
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
    void classFileExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("class-file", console(ClassFileExample::main));
    }

    @Test
    void coreApisExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("core-apis", console(CoreApisExample::main));
    }

    @Test
    void foreignFunctionMemoryExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("foreign-function-memory", console(ForeignFunctionMemoryExample::main));
    }

    @Test
    void gatherersExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("gatherers", console(GatherersExample::main));
    }

    @Test
    void implicitClassesExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("implicit-classes", console(ImplicitClassesExample::main));
    }

    @Test
    void listFormatExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("list-format", console(ListFormatExample::main));
    }

    @Test
    void multiFileLaunchExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("multi-file-launch", console(MultiFileLaunchExample::main));
    }

    @Test
    void scopedValuesExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("scoped-values", console(ScopedValuesExample::main));
    }

    @Test
    void statementsBeforeSuperExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("statements-before-super", console(StatementsBeforeSuperExample::main));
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
    void unnamedVariablesExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("unnamed-variables", console(UnnamedVariablesExample::main));
    }

    @Test
    void vectorApiExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("vector-api", console(VectorApiExample::main));
    }
}
