package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.tutorials.java12.switchexpressions.SwitchExpressionsExample;
import com.tutorials.java12.switchexpressions.SwitchExpressionsExample.Day;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Regression tests for the PREVIEW switch expressions (JEP 325): the guarantees that make arrow
 * labels safer than the classic switch.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class PreviewBehaviourRegressionTest {

    /** An arrow arm never falls through into the next arm. */
    @Test
    void arrowCasesDoNotFallThrough() {
        assertEquals(List.of("rest"), SwitchExpressionsExample.plan(Day.SATURDAY));
    }

    /** Colon-style groups in a switch expression still fall through until a value break. */
    @Test
    void colonCasesStillFallThroughToTheValueBreak() {
        assertEquals(SwitchExpressionsExample.commandCode("run"), SwitchExpressionsExample.commandCode("start"));
    }

    /** The enum switch without default covers every constant. */
    @Test
    void exhaustiveEnumSwitchNeedsNoDefault() {
        for (Day day : Day.values()) {
            SwitchExpressionsExample.letters(day); // would throw if a constant were not covered
        }
    }
}
