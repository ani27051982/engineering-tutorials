package regression;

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
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import support.Golden;

/**
 * Regression suite, part 1: every demo's printed walkthrough must match its golden file in
 * tests/regression/golden, so a change in behaviour (ours or the JDK's) shows up as a readable diff.
 *
 * <p>The demos are deterministic by design (fixed clocks, fixed seeds, sorted maps), and this
 * module is pinned to JDK 8 by .java-version, so the Nashorn and Metaspace outputs are stable too.
 * Regenerate with {@code make golden} after an intended change and review the diff.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class GoldenOutputTest {

    @Test
    void lambdas() {
        Golden.assertMatches("lambdas", Golden.capture(LambdaExample::demo));
    }

    @Test
    void effectivelyFinal() {
        Golden.assertMatches("effectively-final", Golden.capture(EffectivelyFinalExample::demo));
    }

    @Test
    void functionalInterfaces() {
        Golden.assertMatches("functional-interfaces", Golden.capture(FunctionalInterfacesExample::demo));
    }

    @Test
    void methodReferences() {
        Golden.assertMatches("method-references", Golden.capture(MethodReferencesExample::demo));
    }

    @Test
    void interfaceMethods() {
        Golden.assertMatches("interface-methods", Golden.capture(InterfaceMethodsExample::demo));
    }

    @Test
    void streams() {
        Golden.assertMatches("streams", Golden.capture(StreamsExample::demo));
    }

    @Test
    void primitiveStreams() {
        Golden.assertMatches("primitive-streams", Golden.capture(PrimitiveStreamsExample::demo));
    }

    @Test
    void parallelStreams() {
        Golden.assertMatches("parallel-streams", Golden.capture(ParallelStreamsExample::demo));
    }

    @Test
    void collectors() {
        Golden.assertMatches("collectors", Golden.capture(CollectorsExample::demo));
    }

    @Test
    void optional() {
        Golden.assertMatches("optional", Golden.capture(OptionalExample::demo));
    }

    @Test
    void datetime() {
        Golden.assertMatches("datetime", Golden.capture(DateTimeExample::demo));
    }

    @Test
    void completableFuture() {
        Golden.assertMatches("completable-future", Golden.capture(CompletableFutureExample::demo));
    }

    @Test
    void collectionDefaultMethods() {
        Golden.assertMatches("collection-default-methods", Golden.capture(CollectionDefaultMethodsExample::demo));
    }

    @Test
    void stringJoin() {
        Golden.assertMatches("string-join", Golden.capture(StringJoinExample::demo));
    }

    @Test
    void base64() {
        Golden.assertMatches("base64", Golden.capture(Base64Example::demo));
    }

    @Test
    void repeatingAnnotations() {
        Golden.assertMatches("repeating-annotations", Golden.capture(RepeatingAnnotationsExample::demo));
    }

    @Test
    void typeAnnotations() {
        Golden.assertMatches("type-annotations", Golden.capture(TypeAnnotationsExample::demo));
    }

    @Test
    void parameterNames() {
        Golden.assertMatches("parameter-names", Golden.capture(ParameterNamesExample::demo));
    }

    @Test
    void targetTypeInference() {
        Golden.assertMatches("target-type-inference", Golden.capture(TargetTypeInferenceExample::demo));
    }

    @Test
    void concurrencyUpdates() {
        Golden.assertMatches("concurrency-updates", Golden.capture(ConcurrencyUpdatesExample::demo));
    }

    @Test
    void parallelArrays() {
        Golden.assertMatches("parallel-arrays", Golden.capture(ParallelArraysExample::demo));
    }

    @Test
    void comparators() {
        Golden.assertMatches("comparators", Golden.capture(ComparatorExample::demo));
    }

    @Test
    void nashorn() {
        Golden.assertMatches("nashorn", Golden.capture(NashornExample::demo));
    }

    @Test
    void exactArithmetic() {
        Golden.assertMatches("exact-arithmetic", Golden.capture(ExactArithmeticExample::demo));
    }

    @Test
    void filesStreams() {
        Golden.assertMatches("files-streams", Golden.capture(FilesStreamsExample::demo));
    }

    @Test
    void localeMatching() {
        Golden.assertMatches("locale-matching", Golden.capture(LocaleMatchingExample::demo));
    }

    @Test
    void metaspace() {
        Golden.assertMatches("metaspace", Golden.capture(MetaspaceExample::demo));
    }

    @Test
    void securityAdditions() {
        Golden.assertMatches("security-additions", Golden.capture(SecurityAdditionsExample::demo));
    }
}
