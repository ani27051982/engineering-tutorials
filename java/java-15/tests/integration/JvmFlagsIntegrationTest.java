package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import support.JavaProcess;

/**
 * Integration checks that need a fresh JVM: the garbage collectors that became production
 * features in Java 15, the biased-locking deprecation warning, and switching the helpful NPE
 * messages off again for one of the module's own demos.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class JvmFlagsIntegrationTest {

    /** JEP 377: ZGC starts without -XX:+UnlockExperimentalVMOptions. */
    @Test
    void zgcIsAProductOption() {
        JavaProcess.Result result = JavaProcess.run("-XX:+UseZGC", "-version");
        assertEquals(0, result.exitCode, result.toString());
    }

    /** JEP 379: Shenandoah likewise, on JDK builds that include it (most OpenJDK builds do). */
    @Test
    void shenandoahIsAProductOptionWhereBuiltIn() {
        JavaProcess.Result result = JavaProcess.run("-XX:+UseShenandoahGC", "-version");
        assumeFalse(result.output.contains("Unrecognized VM option"), "this JDK build has no Shenandoah");
        assertEquals(0, result.exitCode, result.toString());
    }

    /** JEP 374: enabling biased locking still works but warns that it is deprecated. */
    @Test
    void biasedLockingPrintsDeprecationWarning() {
        JavaProcess.Result result = JavaProcess.run("-XX:+UseBiasedLocking", "-version");
        assertEquals(0, result.exitCode, result.toString());
        assertTrue(result.output.contains("UseBiasedLocking was deprecated in version 15.0"), result.toString());
    }

    /** The default can be reversed: with the flag off, JVM-raised NPEs have no message again. */
    @Test
    void helpfulNpeMessagesCanBeSwitchedOff() {
        JavaProcess.Result on = JavaProcess.runMain("com.tutorials.java15.helpfulnpe.HelpfulNpeExample");
        JavaProcess.Result off = JavaProcess.runMain("com.tutorials.java15.helpfulnpe.HelpfulNpeExample",
                "-XX:-ShowCodeDetailsInExceptionMessages");
        assertEquals(0, on.exitCode, on.toString());
        assertTrue(on.output.contains("parameter:    Cannot invoke \"String.length()\" because \"text\" is null"), on.output);
        assertTrue(off.output.contains("parameter:    null"), off.output);
    }
}
