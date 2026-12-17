package regression;

import com.tutorials.java12.switchexpressions.SwitchExpressionsExample;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import support.Golden;

/**
 * Regression suite for the PREVIEW demo (switch expressions, JEP 325): only runs on JDK 12 with
 * {@code --enable-preview}, which the pom sets for both javac and surefire.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class PreviewGoldenOutputTest {

    /** Switch expressions walkthrough. */
    @Test
    void switchExpressions() {
        Golden.assertMatches("switchexpressions", Golden.capture(SwitchExpressionsExample::demo));
    }
}
