package regression;

import static org.junit.jupiter.api.Assertions.assertFalse;

import com.tutorials.java8.annotations.RepeatingAnnotationsExample;
import com.tutorials.java8.annotations.TypeAnnotationsExample;
import com.tutorials.java8.arrays.ParallelArraysExample;
import com.tutorials.java8.base64.Base64Example;
import com.tutorials.java8.collections.CollectionDefaultMethodsExample;
import com.tutorials.java8.collectors.CollectorsExample;
import com.tutorials.java8.comparators.ComparatorExample;
import com.tutorials.java8.completablefuture.CompletableFutureExample;
import com.tutorials.java8.concurrency.ConcurrencyUpdatesExample;
import com.tutorials.java8.datetime.DateTimeExample;
import com.tutorials.java8.functionalinterfaces.FunctionalInterfacesExample;
import com.tutorials.java8.interfacemethods.InterfaceMethodsExample;
import com.tutorials.java8.jvm.MetaspaceExample;
import com.tutorials.java8.lambdas.EffectivelyFinalExample;
import com.tutorials.java8.lambdas.LambdaExample;
import com.tutorials.java8.localematching.LocaleMatchingExample;
import com.tutorials.java8.methodreferences.MethodReferencesExample;
import com.tutorials.java8.nashorn.NashornExample;
import com.tutorials.java8.nio.FilesStreamsExample;
import com.tutorials.java8.numbers.ExactArithmeticExample;
import com.tutorials.java8.optional.OptionalExample;
import com.tutorials.java8.parameternames.ParameterNamesExample;
import com.tutorials.java8.security.SecurityAdditionsExample;
import com.tutorials.java8.streams.ParallelStreamsExample;
import com.tutorials.java8.streams.PrimitiveStreamsExample;
import com.tutorials.java8.streams.StreamsExample;
import com.tutorials.java8.strings.StringJoinExample;
import com.tutorials.java8.typeinference.TargetTypeInferenceExample;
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
    void base64ExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("base64", console(Base64Example::main));
    }

    @Test
    void collectionDefaultMethodsExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("collection-default-methods", console(CollectionDefaultMethodsExample::main));
    }

    @Test
    void collectorsExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("collectors", console(CollectorsExample::main));
    }

    @Test
    void comparatorExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("comparators", console(ComparatorExample::main));
    }

    @Test
    void completableFutureExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("completable-future", console(CompletableFutureExample::main));
    }

    @Test
    void concurrencyUpdatesExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("concurrency-updates", console(ConcurrencyUpdatesExample::main));
    }

    @Test
    void dateTimeExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("datetime", console(DateTimeExample::main));
    }

    @Test
    void effectivelyFinalExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("effectively-final", console(EffectivelyFinalExample::main));
    }

    @Test
    void exactArithmeticExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("exact-arithmetic", console(ExactArithmeticExample::main));
    }

    @Test
    void filesStreamsExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("files-streams", console(FilesStreamsExample::main));
    }

    @Test
    void functionalInterfacesExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("functional-interfaces", console(FunctionalInterfacesExample::main));
    }

    @Test
    void interfaceMethodsExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("interface-methods", console(InterfaceMethodsExample::main));
    }

    @Test
    void lambdaExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("lambdas", console(LambdaExample::main));
    }

    @Test
    void localeMatchingExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("locale-matching", console(LocaleMatchingExample::main));
    }

    @Test
    void metaspaceExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("metaspace", console(MetaspaceExample::main));
    }

    @Test
    void methodReferencesExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("method-references", console(MethodReferencesExample::main));
    }

    @Test
    void nashornExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("nashorn", console(NashornExample::main));
    }

    @Test
    void optionalExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("optional", console(OptionalExample::main));
    }

    @Test
    void parallelArraysExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("parallel-arrays", console(ParallelArraysExample::main));
    }

    @Test
    void parallelStreamsExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("parallel-streams", console(ParallelStreamsExample::main));
    }

    @Test
    void parameterNamesExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("parameter-names", console(ParameterNamesExample::main));
    }

    @Test
    void primitiveStreamsExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("primitive-streams", console(PrimitiveStreamsExample::main));
    }

    @Test
    void repeatingAnnotationsExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("repeating-annotations", console(RepeatingAnnotationsExample::main));
    }

    @Test
    void securityAdditionsExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("security-additions", console(SecurityAdditionsExample::main));
    }

    @Test
    void streamsExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("streams", console(StreamsExample::main));
    }

    @Test
    void stringJoinExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("string-join", console(StringJoinExample::main));
    }

    @Test
    void targetTypeInferenceExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("target-type-inference", console(TargetTypeInferenceExample::main));
    }

    @Test
    void typeAnnotationsExampleMainPrintsItsWalkthrough() throws Exception {
        Golden.assertMatches("type-annotations", console(TypeAnnotationsExample::main));
    }
}
