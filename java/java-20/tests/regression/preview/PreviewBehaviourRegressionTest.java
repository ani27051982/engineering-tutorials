package regression.preview;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tutorials.java20.incubator.scopedvalues.ScopedValues;
import com.tutorials.java20.preview.foreign.ForeignMemory;
import com.tutorials.java20.preview.patternswitch.JsonRenderer;
import com.tutorials.java20.preview.patternswitch.JsonRenderer.JArray;
import com.tutorials.java20.preview.patternswitch.JsonRenderer.JNumber;
import com.tutorials.java20.preview.recordpatterns.RecordPatterns;
import com.tutorials.java20.preview.recordpatterns.RecordPatterns.Box;
import com.tutorials.java20.preview.recordpatterns.RecordPatternsInLoops;
import java.util.List;
import java.util.NoSuchElementException;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Named regressions for the Java 20 previews and incubators: behaviour that is easy to break
 * by reordering cases or "simplifying" code, or that differs from Java 19 / Java 21.
 *
 * <p>Each test name says what it guards. Runs only on JDK 20 with the preview flags (CI).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class PreviewBehaviourRegressionTest {

    /** Java 20 only: a null element in a record-pattern for loop is a MatchException, not a skip. */
    @Test
    void enhancedForRecordPatternThrowsMatchExceptionOnNull() {
        assertEquals("MatchException (cause NullPointerException)", RecordPatternsInLoops.loopOverNull());
    }

    /** Java 20: Box(var s) on a Box&lt;String&gt; is inferred; the binding stays a String. */
    @Test
    void genericRecordPatternInfersTypeArguments() {
        assertEquals("JAVA!", RecordPatterns.shout(new Box<>("java")));
    }

    /** The guarded empty-array case must stay above the general array case. */
    @Test
    void guardedCaseIsNotDominatedByUnguardedCase() {
        assertEquals("an empty JSON array", JsonRenderer.describe(new JArray(List.of())));
    }

    /** Whole numbers render without ".0"; others keep Double.toString. */
    @Test
    void wholeNumberGuardOnlyMatchesWholeNumbers() {
        assertEquals("3", JsonRenderer.render(new JNumber(3.0)));
        assertEquals("3.5", JsonRenderer.render(new JNumber(3.5)));
    }

    /** Pattern switch without case null keeps the NullPointerException. */
    @Test
    void patternSwitchWithoutCaseNullThrowsNullPointerException() {
        assertThrows(NullPointerException.class, () -> JsonRenderer.renderNullable(null));
    }

    /** A scoped value is unbound again after its where(...) call returns. */
    @Test
    void scopedValueBindingDoesNotLeakPastTheCall() throws Exception {
        ScopedValues.handle("alice", "login");
        assertFalse(ScopedValues.USER.isBound());
        assertThrows(NoSuchElementException.class, ScopedValues.USER::get);
    }

    /** JEP 437: structured subtasks inherit scoped values (new in the second incubator). */
    @Test
    void structuredSubtasksInheritScopedValues() throws Exception {
        assertEquals("subtask 1 sees bob, subtask 2 sees bob", ScopedValues.inheritedByStructuredSubtasks());
    }

    /** A closed arena makes its segments inaccessible (no use-after-free). */
    @Test
    void segmentOfClosedArenaIsNotAccessible() {
        assertEquals("IllegalStateException (scope alive = false)", ForeignMemory.useAfterClose());
    }

    /** Confined arenas reject access from other threads with WrongThreadException. */
    @Test
    void confinedArenaRejectsOtherThreads() throws Exception {
        assertEquals("WrongThreadException", ForeignMemory.accessFromOtherThread());
    }
}
