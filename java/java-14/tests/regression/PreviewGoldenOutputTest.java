package regression;

import com.tutorials.java14.patternmatching.InstanceofPatternExample;
import com.tutorials.java14.records.RecordsExample;
import com.tutorials.java14.textblocks.TextBlocksSecondPreviewExample;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import support.Golden;

/**
 * Regression suite for the three PREVIEW demos of Java 14: records (JEP 359), pattern matching
 * for instanceof (JEP 305) and text blocks, second preview (JEP 368).
 *
 * <p>Preview classes only compile and load on JDK 14 with {@code --enable-preview}, which the pom
 * passes to both javac and surefire. The golden files for these demos were written from the JEP
 * rules and cross-checked against the same code compiled as standard Java on a later JDK, where
 * all three features are final with the same behaviour for these examples.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class PreviewGoldenOutputTest {

    /** Records walkthrough. */
    @Test
    void records() {
        Golden.assertMatches("records", Golden.capture(RecordsExample::demo));
    }

    /** instanceof patterns walkthrough. */
    @Test
    void patternMatching() {
        Golden.assertMatches("patternmatching", Golden.capture(InstanceofPatternExample::demo));
    }

    /** Text blocks (2nd preview) walkthrough. */
    @Test
    void textBlocks() {
        Golden.assertMatches("textblocks", Golden.capture(TextBlocksSecondPreviewExample::demo));
    }
}
