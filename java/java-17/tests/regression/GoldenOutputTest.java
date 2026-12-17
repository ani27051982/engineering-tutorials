package regression;

import com.tutorials.java17.deserializationfilters.DeserializationFiltersExample;
import com.tutorials.java17.encapsulation.EncapsulationExample;
import com.tutorials.java17.floatingpoint.StrictFloatingPointExample;
import com.tutorials.java17.hexformat.HexFormatExample;
import com.tutorials.java17.instantsource.InstantSourceExample;
import com.tutorials.java17.jvmchanges.JvmChangesExample;
import com.tutorials.java17.patternswitch.PatternSwitchExample;
import com.tutorials.java17.randomgenerator.RandomGeneratorExample;
import com.tutorials.java17.sealedclasses.SealedClassesExample;
import com.tutorials.java17.smallapis.SmallApisExample;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import support.Golden;

/**
 * Regression suite, part 1: every demo's printed walkthrough must match its golden file,
 * so a change in behaviour (ours or the JDK's) shows up as a readable diff.
 *
 * <p>The demos are deterministic on purpose (fixed seeds, fixed instants, sorted output), so a
 * difference always means something changed. Regenerate with {@code make golden} and review the
 * diff before committing. {@code patternswitch.txt} comes from a PREVIEW feature (JEP 406), so it
 * only runs on JDK 17 exactly with {@code --enable-preview}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class GoldenOutputTest {

    /** Golden output of {@link SealedClassesExample#demo}, stored in golden/sealedclasses.txt. */
    @Test
    void sealedClasses() {
        Golden.assertMatches("sealedclasses", Golden.capture(SealedClassesExample::demo));
    }

    /** Golden output of {@link PatternSwitchExample#demo}, stored in golden/patternswitch.txt. */
    @Test
    void patternSwitch() {
        Golden.assertMatches("patternswitch", Golden.capture(PatternSwitchExample::demo));
    }

    /** Golden output of {@link RandomGeneratorExample#demo}, stored in golden/randomgenerator.txt. */
    @Test
    void randomGenerator() {
        Golden.assertMatches("randomgenerator", Golden.capture(RandomGeneratorExample::demo));
    }

    /** Golden output of {@link HexFormatExample#demo}, stored in golden/hexformat.txt. */
    @Test
    void hexFormat() {
        Golden.assertMatches("hexformat", Golden.capture(HexFormatExample::demo));
    }

    /** Golden output of {@link DeserializationFiltersExample#demo}, stored in golden/deserializationfilters.txt. */
    @Test
    void deserializationFilters() {
        Golden.assertMatches("deserializationfilters", Golden.capture(DeserializationFiltersExample::demo));
    }

    /** Golden output of {@link EncapsulationExample#demo}, stored in golden/encapsulation.txt. */
    @Test
    void encapsulation() {
        Golden.assertMatches("encapsulation", Golden.capture(EncapsulationExample::demo));
    }

    /** Golden output of {@link StrictFloatingPointExample#demo}, stored in golden/floatingpoint.txt. */
    @Test
    void strictFloatingPoint() {
        Golden.assertMatches("floatingpoint", Golden.capture(StrictFloatingPointExample::demo));
    }

    /** Golden output of {@link InstantSourceExample#demo}, stored in golden/instantsource.txt. */
    @Test
    void instantSource() {
        Golden.assertMatches("instantsource", Golden.capture(InstantSourceExample::demo));
    }

    /** Golden output of {@link JvmChangesExample#demo}, stored in golden/jvmchanges.txt. */
    @Test
    void jvmChanges() {
        Golden.assertMatches("jvmchanges", Golden.capture(JvmChangesExample::demo));
    }

    /** Golden output of {@link SmallApisExample#demo}, stored in golden/smallapis.txt. */
    @Test
    void smallApis() {
        Golden.assertMatches("smallapis", Golden.capture(SmallApisExample::demo));
    }
}
