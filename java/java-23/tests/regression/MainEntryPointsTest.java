package regression;

import static org.junit.jupiter.api.Assertions.assertFalse;

import com.tutorials.java23.coreapis.CoreApisExample;
import com.tutorials.java23.generationalzgcdefault.GenerationalZgcDefaultExample;
import com.tutorials.java23.markdowndoc.MarkdownDocExample;
import com.tutorials.java23.preview.classfile.ClassFileExample;
import com.tutorials.java23.preview.flexibleconstructors.FlexibleConstructorsExample;
import com.tutorials.java23.preview.gatherers.GatherersExample;
import com.tutorials.java23.preview.implicitclasses.ImplicitClassesExample;
import com.tutorials.java23.preview.moduleimports.ModuleImportsExample;
import com.tutorials.java23.preview.primitivepatterns.PrimitivePatternsExample;
import com.tutorials.java23.preview.scopedvalues.ScopedValuesExample;
import com.tutorials.java23.preview.structuredconcurrency.StructuredConcurrencyExample;
import com.tutorials.java23.unsafedeprecation.UnsafeDeprecationExample;
import com.tutorials.java23.vectorapi.VectorApiExample;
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
    void flexibleConstructorsExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("flexible-constructors", console(FlexibleConstructorsExample::main));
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
    void markdownDocExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("markdown-doc", console(MarkdownDocExample::main));
    }

    @Test
    void moduleImportsExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("module-imports", console(ModuleImportsExample::main));
    }

    @Test
    void primitivePatternsExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("primitive-patterns", console(PrimitivePatternsExample::main));
    }

    @Test
    void scopedValuesExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("scoped-values", console(ScopedValuesExample::main));
    }

    @Test
    void structuredConcurrencyExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("structured-concurrency", console(StructuredConcurrencyExample::main));
    }

    @Test
    void vectorApiExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("vector-api", console(VectorApiExample::main));
    }

    @Test
    void generationalZgcDefaultExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("generational-zgc-default", console(GenerationalZgcDefaultExample::main));
    }

    @Test
    void unsafeDeprecationExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("unsafe-deprecation", console(UnsafeDeprecationExample::main));
    }
}
