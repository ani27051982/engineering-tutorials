package regression;

import com.tutorials.java21.emoji.EmojiExample;
import com.tutorials.java21.ffm.ForeignMemoryExample;
import com.tutorials.java21.generationalzgc.GenerationalZgcExample;
import com.tutorials.java21.httpclient.HttpClientCloseExample;
import com.tutorials.java21.instancemain.InstanceMainExample;
import com.tutorials.java21.kem.KemExample;
import com.tutorials.java21.mathclamp.MathClampExample;
import com.tutorials.java21.recordpatterns.RecordPatternsExample;
import com.tutorials.java21.scopedvalues.ScopedValuesExample;
import com.tutorials.java21.sequencedcollections.SequencedCollectionsExample;
import com.tutorials.java21.shuffle.ShuffleExample;
import com.tutorials.java21.stringapis.StringApisExample;
import com.tutorials.java21.stringtemplates.StringTemplatesExample;
import com.tutorials.java21.structuredconcurrency.StructuredConcurrencyExample;
import com.tutorials.java21.switchpatterns.SwitchPatternsExample;
import com.tutorials.java21.unnamed.UnnamedPatternsExample;
import com.tutorials.java21.vectorapi.VectorApiExample;
import com.tutorials.java21.virtualthreads.VirtualThreadsExample;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import support.Golden;

/**
 * Regression suite, part 1: every demo's printed walkthrough must match its golden file under
 * {@code tests/regression/golden}, so a change in behaviour (ours or the JDK's) shows up as a
 * readable diff.
 *
 * <p>The demos are deterministic on purpose: no clock values, no thread ids, seeded randomness,
 * sorted output. The preview demos only run on JDK 21 with {@code --enable-preview}, which the
 * pom passes to surefire.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class GoldenOutputTest {

    /** Virtual threads demo: builders, factories, many blocking tasks. */
    @Test
    void virtualThreads() {
        Golden.assertMatches("virtual-threads", Golden.capture(VirtualThreadsExample::demo));
    }

    /** Record patterns demo: nested and generic deconstruction. */
    @Test
    void recordPatterns() {
        Golden.assertMatches("record-patterns", Golden.capture(RecordPatternsExample::demo));
    }

    /** Pattern switch demo: sealed hierarchies, guards, case null. */
    @Test
    void switchPatterns() {
        Golden.assertMatches("switch-patterns", Golden.capture(SwitchPatternsExample::demo));
    }

    /** Sequenced collections demo: getFirst/getLast, reversed views, putFirst. */
    @Test
    void sequencedCollections() {
        Golden.assertMatches("sequenced-collections", Golden.capture(SequencedCollectionsExample::demo));
    }

    /** KEM demo: only deterministic facts (sizes, algorithm names) are printed, never key bytes. */
    @Test
    void kem() {
        Golden.assertMatches("kem", Golden.capture(KemExample::demo));
    }

    /** New String/StringBuilder methods demo. */
    @Test
    void stringApis() {
        Golden.assertMatches("string-apis", Golden.capture(StringApisExample::demo));
    }

    /** Character.isEmoji family demo. */
    @Test
    void emoji() {
        Golden.assertMatches("emoji", Golden.capture(EmojiExample::demo));
    }

    /** Math.clamp demo. */
    @Test
    void mathClamp() {
        Golden.assertMatches("math-clamp", Golden.capture(MathClampExample::demo));
    }

    /** Seeded shuffle demo: a fixed seed makes the order reproducible. */
    @Test
    void shuffle() {
        Golden.assertMatches("shuffle", Golden.capture(ShuffleExample::demo));
    }

    /** HttpClient close/shutdown demo against a local server. */
    @Test
    void httpClient() {
        Golden.assertMatches("http-client", Golden.capture(HttpClientCloseExample::demo));
    }

    /** Generational ZGC flag table and classification. */
    @Test
    void generationalZgc() {
        Golden.assertMatches("generational-zgc", Golden.capture(GenerationalZgcExample::demo));
    }

    // ---- Preview and incubator features (need --enable-preview / --add-modules) ----

    /** String templates demo (preview in 21). */
    @Test
    void stringTemplates() {
        Golden.assertMatches("string-templates", Golden.capture(StringTemplatesExample::demo));
    }

    /** Unnamed patterns and variables demo (preview in 21). */
    @Test
    void unnamedPatterns() {
        Golden.assertMatches("unnamed-patterns", Golden.capture(UnnamedPatternsExample::demo));
    }

    /** Instance main methods demo (preview in 21). */
    @Test
    void instanceMain() {
        Golden.assertMatches("instance-main", Golden.capture(InstanceMainExample::demo));
    }

    /** Structured concurrency demo (preview in 21). */
    @Test
    void structuredConcurrency() {
        Golden.assertMatches("structured-concurrency", Golden.capture(StructuredConcurrencyExample::demo));
    }

    /** Scoped values demo (preview in 21). */
    @Test
    void scopedValues() {
        Golden.assertMatches("scoped-values", Golden.capture(ScopedValuesExample::demo));
    }

    /** Foreign Function & Memory API demo (third preview in 21). */
    @Test
    void foreignMemory() {
        Golden.assertMatches("foreign-memory", Golden.capture(ForeignMemoryExample::demo));
    }

    /** Vector API demo (incubator): sums are the same on every CPU. */
    @Test
    void vectorApi() {
        Golden.assertMatches("vector-api", Golden.capture(VectorApiExample::demo));
    }
}
