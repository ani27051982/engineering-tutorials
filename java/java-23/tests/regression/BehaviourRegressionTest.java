package regression;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Method;
import java.text.NumberFormat;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Locale;
import java.util.random.RandomGenerator;
import java.util.random.RandomGeneratorFactory;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Regression suite, part 2: named tests that pin Java 23 behaviour which is easy to break or that
 * this release changed. Each test name says what it guards, so a failure after a JDK upgrade
 * reads like a release note.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class BehaviourRegressionTest {

    /** Java 23 removed Thread.suspend() and Thread.resume() (deprecated since 1.2, throwing since 20). */
    @Test
    void threadSuspendAndResumeWereRemoved() {
        assertThrows(NoSuchMethodException.class, () -> Thread.class.getMethod("suspend"));
        assertThrows(NoSuchMethodException.class, () -> Thread.class.getMethod("resume"));
    }

    /** ThreadGroup.stop/suspend/resume were removed in the same change. */
    @Test
    void threadGroupStopSuspendResumeWereRemoved() {
        for (String name : new String[] {"stop", "suspend", "resume"}) {
            assertThrows(NoSuchMethodException.class, () -> ThreadGroup.class.getMethod(name), name);
        }
    }

    /** JEP 471: every memory-access method of Unsafe carries @Deprecated(forRemoval = true, since = "23"). */
    @Test
    void unsafeMemoryAccessIsDeprecatedForRemovalSince23() throws Exception {
        Class<?> unsafe = Class.forName("sun.misc.Unsafe");
        for (String name : new String[] {"putLong", "getLong", "allocateMemory", "freeMemory", "compareAndSwapLong"}) {
            Method method = Arrays.stream(unsafe.getMethods())
                    .filter(m -> m.getName().equals(name))
                    .findFirst()
                    .orElseThrow();
            Deprecated deprecated = method.getAnnotation(Deprecated.class);
            assertTrue(deprecated != null && deprecated.forRemoval(), name);
            assertEquals("23", deprecated.since(), name);
        }
    }

    /** Instant.until(Instant) is the same as Duration.between, including the sign. */
    @Test
    void instantUntilEqualsDurationBetween() {
        Instant a = Instant.parse("2024-01-01T00:00:00Z");
        Instant b = Instant.parse("2024-01-02T03:04:05.5Z");
        assertEquals(Duration.between(a, b), a.until(b));
        assertEquals(Duration.between(b, a), b.until(a));
    }

    /** Strict parsing is opt-in: NumberFormat stays lenient by default for compatibility. */
    @Test
    void numberFormatIsLenientByDefault() throws Exception {
        NumberFormat format = NumberFormat.getIntegerInstance(Locale.US);
        assertFalse(format.isStrict());
        assertEquals(12L, format.parse("12xyz"));
    }

    /** Seeding a non-seedable algorithm throws since 23 (earlier releases ignored the seed). */
    @Test
    void secureRandomFactoryRejectsSeed() {
        assertThrows(UnsupportedOperationException.class,
                () -> RandomGeneratorFactory.of("SecureRandom").create(42L));
    }

    /** The jdk.random module was merged into java.base: the algorithms' classes live there now. */
    @Test
    void randomAlgorithmsLiveInJavaBase() {
        assertEquals("java.base", RandomGenerator.of("L64X128MixRandom").getClass().getModule().getName());
        assertTrue(ModuleLayer.boot().findModule("jdk.random").isEmpty());
    }
}
