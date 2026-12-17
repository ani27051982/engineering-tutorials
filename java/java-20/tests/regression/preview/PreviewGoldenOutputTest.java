package regression.preview;

import com.tutorials.java20.incubator.scopedvalues.ScopedValues;
import com.tutorials.java20.incubator.structuredconcurrency.StructuredConcurrency;
import com.tutorials.java20.preview.foreign.ForeignMemory;
import com.tutorials.java20.preview.patternswitch.JsonRenderer;
import com.tutorials.java20.preview.recordpatterns.RecordPatterns;
import com.tutorials.java20.preview.virtualthreads.VirtualThreads;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import support.Golden;

/**
 * Regression suite for the preview and incubator demos: each walkthrough must match its golden
 * file in {@code tests/regression/golden/preview-*.txt} / {@code incubator-*.txt}.
 *
 * <p>These demos only compile and run on exactly JDK 20 with the enable-preview flag (and the
 * jdk.incubator.concurrent module), so this class runs in CI. Its golden files were written by
 * hand from the demo code; CI is where they are first compared with a real JDK 20 run.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class PreviewGoldenOutputTest {

    /** JEP 429: scoped values. */
    @Test
    void scopedValues() {
        Golden.assertMatches("incubator-scopedvalues", Golden.capture(ScopedValues::demo));
    }

    /** JEP 437: structured concurrency, second incubator. */
    @Test
    void structuredConcurrency() {
        Golden.assertMatches("incubator-structuredconcurrency", Golden.capture(StructuredConcurrency::demo));
    }

    /** JEP 432: record patterns, second preview (with enhanced for). */
    @Test
    void recordPatterns() {
        Golden.assertMatches("preview-recordpatterns", Golden.capture(RecordPatterns::demo));
    }

    /** JEP 433: pattern matching for switch, fourth preview. */
    @Test
    void patternSwitch() {
        Golden.assertMatches("preview-patternswitch", Golden.capture(JsonRenderer::demo));
    }

    /** JEP 436: virtual threads, second preview. */
    @Test
    void virtualThreads() {
        Golden.assertMatches("preview-virtualthreads", Golden.capture(VirtualThreads::demo));
    }

    /** JEP 434: Foreign Function &amp; Memory API, second preview. */
    @Test
    void foreignFunctionAndMemory() {
        Golden.assertMatches("preview-foreign", Golden.capture(ForeignMemory::demo));
    }
}
