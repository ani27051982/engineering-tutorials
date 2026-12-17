package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.tutorials.java11.jvm.GarbageCollectorsExample;
import com.tutorials.java11.jvm.JavaProcess;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link GarbageCollectorsExample}'s flag lists and outcome text (the real JVM
 * launches are in the integration suite).
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class GarbageCollectorsExampleTest {

    /** Experimental collectors need the unlock flag first. */
    @Test
    void flagsStartWithUnlock() {
        assertEquals(List.of("-XX:+UnlockExperimentalVMOptions", "-XX:+UseEpsilonGC"), GarbageCollectorsExample.epsilonFlags());
        assertEquals(List.of("-XX:+UnlockExperimentalVMOptions", "-XX:+UseZGC"), GarbageCollectorsExample.zgcFlags());
    }

    /** Outcome text for success, OOM (on either stream) and other failures. */
    @Test
    void outcomes() {
        assertEquals("finished: done", GarbageCollectorsExample.outcome(new JavaProcess.Result(0, "done\n", "")));
        assertEquals("died with OutOfMemoryError",
                GarbageCollectorsExample.outcome(new JavaProcess.Result(3, "Terminating due to java.lang.OutOfMemoryError", "")));
        assertEquals("died with OutOfMemoryError",
                GarbageCollectorsExample.outcome(new JavaProcess.Result(1, "", "java.lang.OutOfMemoryError: Java heap space")));
        assertEquals("failed with exit code 2", GarbageCollectorsExample.outcome(new JavaProcess.Result(2, "", "boom")));
    }

    /** Result normalises Windows line endings. */
    @Test
    void resultNormalisesLineEndings() {
        assertEquals("a\nb\n", new JavaProcess.Result(0, "a\r\nb\r\n", "").stdout());
    }
}
