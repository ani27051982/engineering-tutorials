package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import com.tutorials.java9.apiadditions.TextAdditionsExample;
import com.tutorials.java9.apiadditions.TimeAndMathAdditionsExample;
import com.tutorials.java9.arrays.ArraysAdditionsExample;
import com.tutorials.java9.collectionfactories.CollectionFactoriesExample;
import com.tutorials.java9.completablefuture.CompletableFutureAdditionsExample;
import com.tutorials.java9.deprecation.EnhancedDeprecationExample;
import com.tutorials.java9.flow.FlowExample;
import com.tutorials.java9.interfaceprivatemethods.PrivateInterfaceMethodsExample;
import com.tutorials.java9.io.InputStreamAdditionsExample;
import com.tutorials.java9.jshell.JShellApiExample;
import com.tutorials.java9.jvm.StringConcatExample;
import com.tutorials.java9.modules.ModulesExample;
import com.tutorials.java9.objects.ObjectsAdditionsExample;
import com.tutorials.java9.optional.OptionalAdditionsExample;
import com.tutorials.java9.processapi.ProcessApiExample;
import com.tutorials.java9.projectcoin.ProjectCoinExample;
import com.tutorials.java9.resourcebundles.Utf8ResourceBundleExample;
import com.tutorials.java9.security.SecurityAdditionsExample;
import com.tutorials.java9.serialfilter.SerializationFilterExample;
import com.tutorials.java9.stackwalker.StackWalkerExample;
import com.tutorials.java9.streams.StreamAdditionsExample;
import com.tutorials.java9.varhandles.MethodHandlesExample;
import com.tutorials.java9.varhandles.VarHandleExample;
import com.tutorials.java9.versionstring.RuntimeVersionExample;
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
    void arraysAdditionsExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("arrays-additions", console(ArraysAdditionsExample::main));
    }

    @Test
    void collectionFactoriesExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("collection-factories", console(CollectionFactoriesExample::main));
    }

    @Test
    void completableFutureAdditionsExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("completable-future-additions", console(CompletableFutureAdditionsExample::main));
    }

    @Test
    void enhancedDeprecationExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("enhanced-deprecation", console(EnhancedDeprecationExample::main));
    }

    @Test
    void flowExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("flow", console(FlowExample::main));
    }

    @Test
    void inputStreamAdditionsExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("input-stream-additions", console(InputStreamAdditionsExample::main));
    }

    @Test
    void jShellApiExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("jshell-api", console(JShellApiExample::main));
    }

    @Test
    void methodHandlesExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("method-handles", console(MethodHandlesExample::main));
    }

    @Test
    void modulesExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("modules", console(ModulesExample::main));
    }

    @Test
    void objectsAdditionsExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("objects-additions", console(ObjectsAdditionsExample::main));
    }

    @Test
    void optionalAdditionsExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("optional-additions", console(OptionalAdditionsExample::main));
    }

    @Test
    void privateInterfaceMethodsExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("private-interface-methods", console(PrivateInterfaceMethodsExample::main));
    }

    @Test
    void projectCoinExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("project-coin", console(ProjectCoinExample::main));
    }

    @Test
    void runtimeVersionExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("runtime-version", console(RuntimeVersionExample::main));
    }

    @Test
    void securityAdditionsExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("security-additions", console(SecurityAdditionsExample::main));
    }

    @Test
    void serializationFilterExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("serialization-filter", console(SerializationFilterExample::main));
    }

    @Test
    void stackWalkerExampleMainPrintsItsWalkthrough() throws Exception {
        // Started from main, the walk over this class's own frames also meets main itself.
        String expected = Golden.capture(StackWalkerExample::demo).replace("level1, demo]", "level1, demo, main]");
        assertEquals(expected, console(StackWalkerExample::main));
    }

    @Test
    void streamAdditionsExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("stream-additions", console(StreamAdditionsExample::main));
    }

    @Test
    void stringConcatExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("string-concat", console(StringConcatExample::main));
    }

    @Test
    void textAdditionsExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("text-additions", console(TextAdditionsExample::main));
    }

    @Test
    void timeAndMathAdditionsExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("time-and-math-additions", console(TimeAndMathAdditionsExample::main));
    }

    @Test
    void utf8ResourceBundleExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("utf8-resource-bundle", console(Utf8ResourceBundleExample::main));
    }

    @Test
    void varHandleExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("var-handle", console(VarHandleExample::main));
    }

    @Test
    void processApiExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("process-api", console(ProcessApiExample::main));
    }
}
