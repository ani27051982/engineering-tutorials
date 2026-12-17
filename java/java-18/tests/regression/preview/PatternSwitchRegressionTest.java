package regression.preview;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tutorials.java18.preview.patternswitch.PatternSwitch;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Named regressions for the Java 18 pattern switch preview: behaviour that is easy to break by
 * reordering cases or by "simplifying" a switch.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class PatternSwitchRegressionTest {

    @Test
    void nullSelectorWithoutCaseNullThrowsNullPointerException() {
        assertThrows(NullPointerException.class, () -> PatternSwitch.withoutCaseNull(null));
    }

    @Test
    void guardedCaseBeforeUnguardedCaseStillWins() {
        assertEquals("an empty string", PatternSwitch.describe(""));
    }

    @Test
    void constantCaseZeroIsNotSwallowedByTheGuardedPattern() {
        assertEquals("zero", PatternSwitch.sign(0));
    }

    @Test
    void boxedIntegerIsNotMatchedByStringPattern() {
        assertEquals("an integer 5", PatternSwitch.describe(5));
    }
}
