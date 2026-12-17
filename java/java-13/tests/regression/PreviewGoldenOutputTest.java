package regression;

import com.tutorials.java13.switchexpressions.SwitchYieldExample;
import com.tutorials.java13.textblocks.TextBlocksExample;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import support.Golden;

/**
 * Regression suite for the two PREVIEW demos of Java 13: text blocks (JEP 355, 1st preview) and
 * switch expressions with {@code yield} (JEP 354, 2nd preview).
 *
 * <p>Preview classes only compile and load on JDK 13 with {@code --enable-preview}, which the pom
 * passes to both javac and surefire. The golden files for these demos were written by hand from
 * the JEP rules (and cross-checked against the same code compiled as standard Java on a later JDK,
 * where both features are final with identical behaviour for these examples).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class PreviewGoldenOutputTest {

    /** Text blocks walkthrough. */
    @Test
    void textBlocks() {
        Golden.assertMatches("textblocks", Golden.capture(TextBlocksExample::demo));
    }

    /** Switch expressions with yield walkthrough. */
    @Test
    void switchYield() {
        Golden.assertMatches("switchyield", Golden.capture(SwitchYieldExample::demo));
    }
}
