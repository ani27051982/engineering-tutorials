package regression;

import com.tutorials.java20.accessflags.AccessFlags;
import com.tutorials.java20.changedbehaviour.ChangedBehaviour;
import com.tutorials.java20.halfprecision.HalfPrecision;
import com.tutorials.java20.lossyconversions.LossyConversions;
import com.tutorials.java20.regexnamedgroups.NamedGroups;
import com.tutorials.java20.unicode15.Unicode15;
import com.tutorials.java20.urlfactory.UrlFactory;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import support.Golden;

/**
 * Regression suite, part 1: every standard demo's printed walkthrough must match its golden
 * file, so a change in behaviour (ours or the JDK's) shows up as a readable diff. Preview and
 * incubator demos have their own golden test in {@code regression.preview}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class GoldenOutputTest {

    @Test
    void regexNamedGroups() {
        Golden.assertMatches("regexnamedgroups", Golden.capture(NamedGroups::demo));
    }

    @Test
    void accessFlags() {
        Golden.assertMatches("accessflags", Golden.capture(AccessFlags::demo));
    }

    @Test
    void halfPrecision() {
        Golden.assertMatches("halfprecision", Golden.capture(HalfPrecision::demo));
    }

    @Test
    void urlFactory() {
        Golden.assertMatches("urlfactory", Golden.capture(UrlFactory::demo));
    }

    @Test
    void unicode15() {
        Golden.assertMatches("unicode15", Golden.capture(Unicode15::demo));
    }

    @Test
    void changedBehaviour() {
        Golden.assertMatches("changedbehaviour", Golden.capture(ChangedBehaviour::demo));
    }

    @Test
    void lossyConversions() {
        Golden.assertMatches("lossyconversions", Golden.capture(LossyConversions::demo));
    }
}
