package integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java11.jvm.GarbageCollectorsExample;
import com.tutorials.java11.jvm.JavaProcess;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Integration tests for the JVM-level features of Java 11, using real child JVMs: Epsilon versus
 * G1 on the same program (launched from source), ZGC start-up, and Flight Recorder started from
 * the command line.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class JvmFeaturesIntegrationTest {

    private final Path module = Path.of("").toAbsolutePath();

    /** G1 reclaims the garbage; Epsilon runs out of a 64 MB heap on the same program. */
    @Test
    void epsilonRunsOutOfHeapWhereG1Finishes() {
        JavaProcess.Result g1 = GarbageCollectorsExample.allocate(module, List.of(), 256);
        assertEquals(0, g1.exitCode(), g1.stderr());
        assertEquals("finished: allocated 256 MB, checksum 256", GarbageCollectorsExample.outcome(g1));

        JavaProcess.Result epsilon = GarbageCollectorsExample.allocate(module, GarbageCollectorsExample.epsilonFlags(), 256);
        assertNotEquals(0, epsilon.exitCode());
        assertEquals("died with OutOfMemoryError", GarbageCollectorsExample.outcome(epsilon));
    }

    /** Epsilon is fine when the program allocates less than the heap. */
    @Test
    void epsilonFinishesSmallJobs() {
        JavaProcess.Result epsilon = GarbageCollectorsExample.allocate(module, GarbageCollectorsExample.epsilonFlags(), 4);
        assertEquals(0, epsilon.exitCode(), epsilon.stdout() + epsilon.stderr());
    }

    /** Without the unlock flag an experimental collector is refused. */
    @Test
    void experimentalCollectorNeedsUnlock() {
        JavaProcess.Result result = JavaProcess.run(module, "-XX:+UseEpsilonGC", "-version");
        assertNotEquals(0, result.exitCode());
        assertTrue(result.stderr().contains("UnlockExperimentalVMOptions"), result.stderr());
    }

    /** The JVM starts with ZGC (Linux/x64 in Java 11). */
    @Test
    void zgcStarts() {
        List<String> args = new ArrayList<>(GarbageCollectorsExample.zgcFlags());
        args.add("-version");
        JavaProcess.Result result = JavaProcess.run(module, args);
        assertEquals(0, result.exitCode(), result.stderr());
    }

    /** -XX:StartFlightRecording records JDK events into a file that the jdk.jfr API can read. */
    @Test
    void flightRecorderFromTheCommandLine(@TempDir Path dir) throws Exception {
        Path jfr = dir.resolve("run.jfr");
        JavaProcess.Result result = JavaProcess.run(module,
                "-XX:StartFlightRecording=filename=" + jfr, "samples/sourcelaunch/Hello.java", "JFR");
        assertEquals(0, result.exitCode(), result.stderr());
        assertTrue(Files.size(jfr) > 0, "recording dumped at exit");
        Set<String> types = new TreeSet<>();
        for (RecordedEvent event : RecordingFile.readAllEvents(jfr)) {
            types.add(event.getEventType().getName());
        }
        assertTrue(types.contains("jdk.JVMInformation"), "JVM events recorded: " + types);
    }
}
