package regression;

import com.tutorials.java26.aotcache.AotCacheAnyGcExample;
import com.tutorials.java26.finalfields.FinalFieldMutationExample;
import com.tutorials.java26.hpke.HpkeExample;
import com.tutorials.java26.http3.Http3ClientExample;
import com.tutorials.java26.newapis.NewApisExample;
import com.tutorials.java26.removals.RemovalsExample;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import support.Golden;

/**
 * Regression suite, part 1: every standard (non-preview) demo's printed walkthrough must match
 * its golden file in {@code tests/regression/golden}, so a change in behaviour (ours or the
 * JDK's) shows up as a readable diff. Preview demos have their own class in
 * {@code regression.preview}. Regenerate with {@code make golden} and review the diff.
 *
 * <p>The golden files of this folder were first written by hand (no JDK 26 was available where
 * they were written) and are confirmed by CI on JDK 26.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class GoldenOutputTest {

    @Test
    void finalFieldMutation() {
        Golden.assertMatches("finalfields", Golden.capture(FinalFieldMutationExample::demo));
    }

    @Test
    void removals() {
        Golden.assertMatches("removals", Golden.capture(RemovalsExample::demo));
    }

    @Test
    void aotCacheAnyGc() {
        Golden.assertMatches("aotcache", Golden.capture(AotCacheAnyGcExample::demo));
    }

    @Test
    void http3Client() {
        Golden.assertMatches("http3", Golden.capture(Http3ClientExample::demo));
    }

    @Test
    void newApis() {
        Golden.assertMatches("newapis", Golden.capture(NewApisExample::demo));
    }

    @Test
    void hpke() {
        Golden.assertMatches("hpke", Golden.capture(HpkeExample::demo));
    }
}
