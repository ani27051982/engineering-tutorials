package regression;

import com.tutorials.java15.datagramsocket.DatagramSocketExample;
import com.tutorials.java15.eddsa.EdDsaExample;
import com.tutorials.java15.helpfulnpe.HelpfulNpeExample;
import com.tutorials.java15.hiddenclasses.HiddenClassesExample;
import com.tutorials.java15.jvmchanges.JvmChangesExample;
import com.tutorials.java15.patternmatching.PatternMatchingExample;
import com.tutorials.java15.records.RecordsExample;
import com.tutorials.java15.sealedclasses.SealedClassesExample;
import com.tutorials.java15.smallapis.SmallApisExample;
import com.tutorials.java15.stringapi.StringApiExample;
import com.tutorials.java15.textblocks.TextBlocksExample;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import support.Golden;

/**
 * Regression suite, part 1: every demo's printed walkthrough must match its golden file,
 * so a change in behaviour (ours or the JDK's) shows up as a readable diff.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class GoldenOutputTest {

    @Test
    void textBlocks() {
        Golden.assertMatches("textblocks", Golden.capture(TextBlocksExample::demo));
    }

    @Test
    void stringApi() {
        Golden.assertMatches("stringapi", Golden.capture(StringApiExample::demo));
    }

    @Test
    void sealedClasses() {
        Golden.assertMatches("sealedclasses", Golden.capture(SealedClassesExample::demo));
    }

    @Test
    void records() {
        Golden.assertMatches("records", Golden.capture(RecordsExample::demo));
    }

    @Test
    void patternMatching() {
        Golden.assertMatches("patternmatching", Golden.capture(PatternMatchingExample::demo));
    }

    @Test
    void hiddenClasses() {
        Golden.assertMatches("hiddenclasses", Golden.capture(HiddenClassesExample::demo));
    }

    @Test
    void edDsa() {
        Golden.assertMatches("eddsa", Golden.capture(EdDsaExample::demo));
    }

    @Test
    void helpfulNpe() {
        Golden.assertMatches("helpfulnpe", Golden.capture(HelpfulNpeExample::demo));
    }

    @Test
    void smallApis() {
        Golden.assertMatches("smallapis", Golden.capture(SmallApisExample::demo));
    }

    @Test
    void datagramSocket() {
        Golden.assertMatches("datagramsocket", Golden.capture(DatagramSocketExample::demo));
    }

    @Test
    void jvmChanges() {
        Golden.assertMatches("jvmchanges", Golden.capture(JvmChangesExample::demo));
    }
}
