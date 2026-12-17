package regression;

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
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import support.Golden;

/**
 * Regression suite, part 1: every demo's printed walkthrough must match its golden file in
 * tests/regression/golden, so a change in behaviour (ours or the JDK's) shows up as a readable diff.
 *
 * <p>The demos avoid clocks, pids, thread names and hash order, so the files are stable across
 * runs. They were generated on JDK 11 with {@code --release 9} and avoid output whose text
 * differs between JDK 9 and 11 (for example java.sql's full requires list). Regenerate with {@code make golden} after an intended change and review the diff.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class GoldenOutputTest {

    @Test
    void textAdditions() {
        Golden.assertMatches("text-additions", Golden.capture(TextAdditionsExample::demo));
    }

    @Test
    void timeAndMathAdditions() {
        Golden.assertMatches("time-and-math-additions", Golden.capture(TimeAndMathAdditionsExample::demo));
    }

    @Test
    void arraysAdditions() {
        Golden.assertMatches("arrays-additions", Golden.capture(ArraysAdditionsExample::demo));
    }

    @Test
    void collectionFactories() {
        Golden.assertMatches("collection-factories", Golden.capture(CollectionFactoriesExample::demo));
    }

    @Test
    void completableFutureAdditions() {
        Golden.assertMatches("completable-future-additions", Golden.capture(CompletableFutureAdditionsExample::demo));
    }

    @Test
    void enhancedDeprecation() {
        Golden.assertMatches("enhanced-deprecation", Golden.capture(EnhancedDeprecationExample::demo));
    }

    @Test
    void flow() {
        Golden.assertMatches("flow", Golden.capture(FlowExample::demo));
    }

    @Test
    void privateInterfaceMethods() {
        Golden.assertMatches("private-interface-methods", Golden.capture(PrivateInterfaceMethodsExample::demo));
    }

    @Test
    void inputStreamAdditions() {
        Golden.assertMatches("input-stream-additions", Golden.capture(InputStreamAdditionsExample::demo));
    }

    @Test
    void jshellApi() {
        Golden.assertMatches("jshell-api", Golden.capture(JShellApiExample::demo));
    }

    @Test
    void stringConcat() {
        Golden.assertMatches("string-concat", Golden.capture(StringConcatExample::demo));
    }

    @Test
    void modules() {
        Golden.assertMatches("modules", Golden.capture(ModulesExample::demo));
    }

    @Test
    void objectsAdditions() {
        Golden.assertMatches("objects-additions", Golden.capture(ObjectsAdditionsExample::demo));
    }

    @Test
    void optionalAdditions() {
        Golden.assertMatches("optional-additions", Golden.capture(OptionalAdditionsExample::demo));
    }

    @Test
    void processApi() {
        Golden.assertMatches("process-api", Golden.capture(ProcessApiExample::demo));
    }

    @Test
    void projectCoin() {
        Golden.assertMatches("project-coin", Golden.capture(ProjectCoinExample::demo));
    }

    @Test
    void utf8ResourceBundle() {
        Golden.assertMatches("utf8-resource-bundle", Golden.capture(Utf8ResourceBundleExample::demo));
    }

    @Test
    void securityAdditions() {
        Golden.assertMatches("security-additions", Golden.capture(SecurityAdditionsExample::demo));
    }

    @Test
    void serializationFilter() {
        Golden.assertMatches("serialization-filter", Golden.capture(SerializationFilterExample::demo));
    }

    @Test
    void stackWalker() {
        Golden.assertMatches("stack-walker", Golden.capture(StackWalkerExample::demo));
    }

    @Test
    void streamAdditions() {
        Golden.assertMatches("stream-additions", Golden.capture(StreamAdditionsExample::demo));
    }

    @Test
    void methodHandles() {
        Golden.assertMatches("method-handles", Golden.capture(MethodHandlesExample::demo));
    }

    @Test
    void varHandle() {
        Golden.assertMatches("var-handle", Golden.capture(VarHandleExample::demo));
    }

    @Test
    void runtimeVersion() {
        Golden.assertMatches("runtime-version", Golden.capture(RuntimeVersionExample::demo));
    }
}
