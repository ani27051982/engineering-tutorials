package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.tutorials.java14.jvm.JvmFeaturesExample;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for the JVM flag helpers (the real JVM runs are in the integration suite).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class JvmFeaturesExampleTest {

    /** NUMA needs G1 selected explicitly only for clarity; the order of flags does not matter. */
    @Test
    void numaFlags() {
        assertEquals(List.of("-XX:+UseG1GC", "-XX:+UseNUMA"), JvmFeaturesExample.g1NumaFlags());
    }

    /** ZGC is still experimental in 14: the unlock flag comes first. */
    @Test
    void zgcFlags() {
        assertEquals("-XX:+UnlockExperimentalVMOptions", JvmFeaturesExample.zgcFlags().get(0));
    }

    /** The helpful NPE flags differ only in the sign. */
    @Test
    void helpfulNpeFlags() {
        assertEquals(JvmFeaturesExample.HELPFUL_NPE_ON.replace('+', '-'), JvmFeaturesExample.HELPFUL_NPE_OFF);
    }
}
