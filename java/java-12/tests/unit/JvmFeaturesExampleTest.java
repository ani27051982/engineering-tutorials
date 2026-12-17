package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java12.jvm.JavaProcess;
import com.tutorials.java12.jvm.JvmFeaturesExample;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link JvmFeaturesExample}'s flags and paths (real launches are in the
 * integration suite).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class JvmFeaturesExampleTest {

    /** Shenandoah is experimental in 12: unlock first. */
    @Test
    void shenandoahFlags() {
        assertEquals(List.of("-XX:+UnlockExperimentalVMOptions", "-XX:+UseShenandoahGC"), JvmFeaturesExample.shenandoahFlags());
    }

    /** The periodic GC flag, and its validation. */
    @Test
    void periodicGcFlag() {
        assertEquals("-XX:G1PeriodicGCInterval=0", JvmFeaturesExample.periodicGcFlag(0));
        assertThrows(IllegalArgumentException.class, () -> JvmFeaturesExample.periodicGcFlag(-1));
    }

    /** The CDS archive is looked up under java.home. */
    @Test
    void cdsArchivePath() {
        assertTrue(JvmFeaturesExample.defaultCdsArchive().endsWith("lib/server/classes.jsa"));
        assertTrue(JvmFeaturesExample.defaultCdsArchive().startsWith(System.getProperty("java.home")));
    }

    /** JavaProcess.Result keeps what it was given (with normalised line endings). */
    @Test
    void resultValue() {
        JavaProcess.Result result = new JavaProcess.Result(1, "o\r\n", "e");
        assertEquals(1, result.exitCode());
        assertEquals("o\n", result.stdout());
        assertEquals("e", result.stderr());
    }
}
