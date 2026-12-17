package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java26.finalfields.FinalFieldMutationExample;
import com.tutorials.java26.finalfields.FinalFieldMutationExample.Point;
import com.tutorials.java26.finalfields.FinalFieldMutationExample.Settings;
import com.tutorials.java26.removals.RemovalsExample;
import com.tutorials.java26.support.JavaLauncher;
import java.net.MulticastSocket;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Unit tests for JEP 500 (final field mutation warnings) and the Java 26 removals (JEP 504 Applet
 * API, {@code Thread.stop}, {@code MulticastSocket} TTL methods). The child-JVM checks of the
 * JEP 500 modes are in {@code integration.JvmLaunchIntegrationTest}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class FinalFieldsAndRemovalsTest {

    static java.util.List<String> appletClasses() {
        return RemovalsExample.APPLET_CLASSES;
    }

    /** In-process behaviour of {@link FinalFieldMutationExample}. */
    @Nested
    class FinalFields {

        @Test
        void defaultModeStillAllowsTheMutation() {
            // Surefire runs this JVM in the default "warn" mode: the write succeeds (and a warning
            // goes to stderr once). A future release will make "deny" the default.
            assertEquals("mutated to changed", FinalFieldMutationExample.mutate(new Settings("original"), "changed"));
        }

        @Test
        void recordFieldsWereNeverWritable() {
            assertEquals("IllegalAccessException", FinalFieldMutationExample.mutateRecord(new Point(1, 2)));
        }

        @Test
        void theSupportedAlternativeCreatesANewObject() {
            Settings original = new Settings("safe");
            Settings changed = FinalFieldMutationExample.withMode(original, "fast");
            assertNotSame(original, changed);
            assertEquals("safe", original.mode());
            assertEquals("fast", changed.mode());
        }

        @Test
        void warningDetectionLooksAtStderrOnly() {
            String warning = "WARNING: Final field mode in class X has been mutated reflectively by class Y";
            assertTrue(FinalFieldMutationExample.warned(new JavaLauncher.Result(0, "", warning)));
            assertFalse(FinalFieldMutationExample.warned(new JavaLauncher.Result(0, warning, "")));
            assertFalse(FinalFieldMutationExample.warned(new JavaLauncher.Result(0, "", "WARNING: something else")));
        }
    }

    /** What Java 26 removed. */
    @Nested
    class Removals {

        @ParameterizedTest
        @MethodSource("unit.FinalFieldsAndRemovalsTest#appletClasses")
        void appletApiIsGone(String className) {
            assertFalse(RemovalsExample.classExists(className), className);
        }

        @Test
        void restOfJavaDesktopIsStillThere() {
            assertTrue(RemovalsExample.classExists("java.awt.Frame"));
            assertTrue(RemovalsExample.classExists("javax.swing.JFrame"));
        }

        @Test
        void threadStopIsGone() {
            assertFalse(RemovalsExample.methodExists(Thread.class, "stop"));
            assertTrue(RemovalsExample.methodExists(Thread.class, "interrupt"));
        }

        @Test
        void multicastTtlMethodsAreGoneButTimeToLiveRemains() {
            assertFalse(RemovalsExample.methodExists(MulticastSocket.class, "setTTL", byte.class));
            assertFalse(RemovalsExample.methodExists(MulticastSocket.class, "getTTL"));
            assertTrue(RemovalsExample.methodExists(MulticastSocket.class, "setTimeToLive", int.class));
        }
    }
}
