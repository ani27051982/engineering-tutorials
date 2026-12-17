package regression.preview;

import com.tutorials.java18.preview.patternswitch.PatternSwitch;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import support.Golden;

/**
 * Regression suite for the preview demo (JEP 420): its walkthrough must match the golden file.
 * Runs only on JDK 18 with preview enabled.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class PreviewGoldenOutputTest {

    @Test
    void patternSwitch() {
        Golden.assertMatches("preview-patternswitch", Golden.capture(PatternSwitch::demo));
    }
}
