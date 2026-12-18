package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import com.tutorials.java21.generationalzgc.GenerationalZgcExample;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link GenerationalZgcExample}: bean-name classification and the command line.
 * The real JVM check is in the integration suite.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class GenerationalZgcExampleTest {

    /** Collector MXBean names tell generational and single-generation ZGC apart. */
    @Test
    void classifiesBeanNames() {
        assertEquals("generational ZGC", GenerationalZgcExample.classify(List.of("ZGC Minor Cycles")));
        assertEquals("non-generational ZGC", GenerationalZgcExample.classify(List.of("ZGC Cycles")));
        assertEquals("not ZGC", GenerationalZgcExample.classify(List.of()));
    }

    /** In Java 21 generational mode needs both flags. */
    @Test
    void commandContainsBothFlags() {
        assertEquals(List.of("java", "-XX:+UseZGC", "-XX:+ZGenerational", "Main"),
                GenerationalZgcExample.generationalZgcCommand("java", "Main"));
    }

    /** Every JVM has at least one garbage collector MXBean. */
    @Test
    void runningJvmReportsAtLeastOneCollector() {
        assertFalse(GenerationalZgcExample.collectorNames().isEmpty());
    }

    /** {@code main --probe} prints this JVM's collector names and how they classify. */
    @Test
    void probePrintsCollectorNamesAndMode() {
        PrintStream original = System.out;
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        System.setOut(new PrintStream(bytes, true, StandardCharsets.UTF_8));
        try {
            GenerationalZgcExample.main(new String[] {"--probe"});
        } finally {
            System.setOut(original);
        }
        List<String> names = GenerationalZgcExample.collectorNames();
        assertEquals(names + System.lineSeparator() + GenerationalZgcExample.classify(names) + System.lineSeparator(),
                bytes.toString(StandardCharsets.UTF_8));
    }
}
