package regression.preview;

import com.tutorials.java19.incubator.structuredconcurrency.StructuredConcurrency;
import com.tutorials.java19.preview.foreign.ForeignMemory;
import com.tutorials.java19.preview.patternswitch.ExpressionEvaluator;
import com.tutorials.java19.preview.recordpatterns.RecordPatterns;
import com.tutorials.java19.preview.virtualthreads.VirtualThreads;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import support.Golden;

/**
 * Regression suite for the preview and incubator demos: each walkthrough must match its golden
 * file in {@code tests/regression/golden/preview-*.txt} / {@code incubator-*.txt}.
 *
 * <p>These demos only compile and run on exactly JDK 19 with the enable-preview flag (and the
 * structured-concurrency module added), so this class runs in CI. Its golden files were written
 * by hand from the demo code; CI is where they are first compared with a real JDK 19 run.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class PreviewGoldenOutputTest {

    /** JEP 425: virtual threads (the 10,000-task line proves they all finished, not how fast). */
    @Test
    void virtualThreads() {
        Golden.assertMatches("preview-virtualthreads", Golden.capture(VirtualThreads::demo));
    }

    /** JEP 405: record patterns, including nested and generic ones. */
    @Test
    void recordPatterns() {
        Golden.assertMatches("preview-recordpatterns", Golden.capture(RecordPatterns::demo));
    }

    /** JEP 427: pattern matching for switch with {@code when} guards and {@code case null}. */
    @Test
    void patternSwitch() {
        Golden.assertMatches("preview-patternswitch", Golden.capture(ExpressionEvaluator::demo));
    }

    /** JEP 424: Foreign Function &amp; Memory API (strlen downcall, segments, safety checks). */
    @Test
    void foreignFunctionAndMemory() {
        Golden.assertMatches("preview-foreign", Golden.capture(ForeignMemory::demo));
    }

    /** JEP 428: structured concurrency (incubator module jdk.incubator.concurrent). */
    @Test
    void structuredConcurrency() {
        Golden.assertMatches("incubator-structuredconcurrency", Golden.capture(StructuredConcurrency::demo));
    }
}
