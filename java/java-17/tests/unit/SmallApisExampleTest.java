package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java17.smallapis.SmallApisExample;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link SmallApisExample}: {@code Map.Entry.copyOf},
 * {@code Process.inputReader()/errorReader()} and {@code MethodHandles.tableSwitch}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class SmallApisExampleTest {

    /** The copy is frozen: later map updates do not show, and it cannot be modified itself. */
    @Test
    void entryCopyIsASnapshot() {
        Map<String, Integer> map = new HashMap<>(Map.of("k", 1));
        Map.Entry<String, Integer> copy = SmallApisExample.snapshot(map, "k");
        map.put("k", 2);
        assertEquals(1, copy.getValue());
        assertThrows(UnsupportedOperationException.class, () -> copy.setValue(3));
    }

    /** Asking for a missing key is our own error. */
    @Test
    void snapshotOfMissingKeyFails() {
        assertThrows(IllegalArgumentException.class, () -> SmallApisExample.snapshot(Map.of(), "x"));
    }

    /** Map.Entry.copyOf rejects null keys and values, like the other immutable collections. */
    @Test
    void entryCopyRejectsNulls() {
        Map<String, Integer> map = new HashMap<>();
        map.put("k", null);
        assertThrows(NullPointerException.class, () -> SmallApisExample.snapshot(map, "k"));
    }

    /** errorReader() reads the child's stderr; "java -version" prints there. */
    @Test
    void errorReaderReadsStderr() {
        String java = Paths.get(System.getProperty("java.home"), "bin", "java").toString();
        List<String> lines = SmallApisExample.stderrLines(List.of(java, "-version"));
        assertTrue(lines.get(0).contains("\"17"), lines.toString());
    }

    /** inputReader() reads stdout; "java --version" (two dashes) prints there instead. */
    @Test
    void inputReaderReadsStdout() {
        String java = Paths.get(System.getProperty("java.home"), "bin", "java").toString();
        List<String> lines = SmallApisExample.stdoutLines(List.of(java, "--version"));
        assertTrue(lines.stream().anyMatch(l -> l.contains(" 17")), lines.toString());
    }

    /** tableSwitch picks case i for 0 <= i < n and the default for everything else. */
    @Test
    void tableSwitchUsesDefaultOutsideTheTable() {
        assertEquals("zero", SmallApisExample.tableSwitch(0));
        assertEquals("one", SmallApisExample.tableSwitch(1));
        assertEquals("many", SmallApisExample.tableSwitch(2));
        assertEquals("many", SmallApisExample.tableSwitch(Integer.MIN_VALUE));
    }

    /** The snapshot search skips other entries and rejects a key that is not there. */
    @Test
    void snapshotSkipsOtherEntriesAndRejectsAMissingKey() {
        Map<String, Integer> stock = new LinkedHashMap<>();
        stock.put("apples", 3);
        stock.put("pears", 5);
        assertEquals(Map.entry("pears", 5), SmallApisExample.snapshot(stock, "pears"));
        assertThrows(IllegalArgumentException.class, () -> SmallApisExample.snapshot(stock, "plums"));
    }

    /** A child that also fills the OTHER stream must not block for ever on a full pipe. */
    @Test
    void readersDoNotHangWhenTheOtherStreamIsFull() {
        String java = Paths.get(System.getProperty("java.home"), "bin", "java").toString();
        // PrintFlagsFinal writes about 100 KB to stdout (more than a pipe holds), -version goes to stderr.
        List<String> version = assertTimeoutPreemptively(Duration.ofSeconds(60),
                () -> SmallApisExample.stderrLines(List.of(java, "-XX:+UnlockDiagnosticVMOptions",
                        "-XX:+UnlockExperimentalVMOptions", "-XX:+PrintFlagsFinal", "-version")));
        assertTrue(version.stream().anyMatch(l -> l.contains("\"17")), version.toString());
        // The class-loading log goes to stderr here, --version goes to stdout.
        List<String> stdout = assertTimeoutPreemptively(Duration.ofSeconds(60),
                () -> SmallApisExample.stdoutLines(List.of(java, "-Xlog:class+load*=debug:stderr", "--version")));
        assertTrue(stdout.stream().anyMatch(l -> l.contains(" 17")), stdout.toString());
    }
}
