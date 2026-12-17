package regression.preview;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java19.preview.foreign.ForeignMemory;
import com.tutorials.java19.preview.patternswitch.ExpressionEvaluator;
import com.tutorials.java19.preview.patternswitch.ExpressionEvaluator.Const;
import com.tutorials.java19.preview.patternswitch.ExpressionEvaluator.Mul;
import com.tutorials.java19.preview.recordpatterns.RecordPatterns;
import com.tutorials.java19.preview.recordpatterns.RecordPatterns.Box;
import com.tutorials.java19.preview.recordpatterns.RecordPatterns.Point;
import com.tutorials.java19.preview.virtualthreads.VirtualThreads;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Named regressions for the Java 19 previews: behaviour that is easy to break by reordering
 * cases, "simplifying" a pattern, or that changed between the previews and the final features.
 *
 * <p>Each test name says what it guards. Runs only on JDK 19 with the enable-preview flag (CI).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class PreviewBehaviourRegressionTest {

    /** Java 19 (JEP 427): without {@code case null} a pattern switch still throws NPE on null. */
    @Test
    void patternSwitchWithoutCaseNullThrowsNullPointerException() {
        assertThrows(NullPointerException.class, () -> ExpressionEvaluator.kindWithoutNullCase(null));
    }

    /** {@code case null, default} must keep catching null; dropping "null" would bring back the NPE. */
    @Test
    void caseNullDefaultCatchesNull() {
        assertEquals("unsupported: null", ExpressionEvaluator.classify(null));
    }

    /** The guarded "x * 0" case must stay above the plain Mul case, or it is never reached. */
    @Test
    void guardedCasesComeBeforeTheirUnguardedType() {
        assertEquals(new Const(0), ExpressionEvaluator.simplify(new Mul(new Const(9), new Const(0))));
    }

    /** A record pattern never matches null, even when all its components would. */
    @Test
    void recordPatternDoesNotMatchNull() {
        assertEquals(0, RecordPatterns.sumIfPoint(null));
    }

    /** A {@code var} component pattern is unconditional, so it also matches a null component. */
    @Test
    void varComponentPatternMatchesNullComponent() {
        assertEquals(-1, RecordPatterns.lengthOfBoxedString(new Box<>(null)));
    }

    /** Guards on record components are evaluated in order: (0,0) is "origin", not a quadrant. */
    @Test
    void originGuardWinsOverLaterGuards() {
        assertEquals("origin", RecordPatterns.quadrant(new Point(0, 0)));
    }

    /** Virtual threads are always daemon threads; setDaemon(false) must keep failing. */
    @Test
    void virtualThreadsCannotBecomeNonDaemon() {
        assertEquals("IllegalArgumentException", VirtualThreads.setDaemonFalse());
    }

    /** newVirtualThreadPerTaskExecutor runs every task on a fresh virtual thread. */
    @Test
    void perTaskExecutorUsesVirtualThreads() throws Exception {
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<Boolean> virtual = executor.submit(() -> Thread.currentThread().isVirtual());
            assertTrue(virtual.get());
        }
        assertFalse(Thread.currentThread().isVirtual());
    }

    /** Java 19 throws the new WrongThreadException (not IllegalStateException) for confined access. */
    @Test
    void confinedSegmentFromAnotherThreadThrowsWrongThreadException() throws Exception {
        assertEquals("WrongThreadException", ForeignMemory.accessFromOtherThread());
    }

    /** A closed session must make its segments unusable instead of reading freed memory. */
    @Test
    void segmentOfClosedSessionIsNotAccessible() {
        assertEquals("IllegalStateException", ForeignMemory.useAfterClose());
    }
}
