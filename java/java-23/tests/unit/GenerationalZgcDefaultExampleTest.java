package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import com.tutorials.java23.generationalzgcdefault.GenerationalZgcDefaultExample;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link GenerationalZgcDefaultExample}: classifying a JVM's collector from the
 * names of its {@code GarbageCollectorMXBean}s. The real child-JVM check is in
 * {@code JvmOptionsIntegrationTest}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class GenerationalZgcDefaultExampleTest {

    /** Generational ZGC exposes separate minor and major collectors. */
    @Test
    void minorCyclesMeanGenerational() {
        assertEquals("generational ZGC",
                GenerationalZgcDefaultExample.classify(List.of("ZGC Major Cycles", "ZGC Minor Cycles")));
    }

    /** The old single-generation ZGC only has "ZGC Cycles" / "ZGC Pauses". */
    @Test
    void plainCyclesMeanNonGenerational() {
        assertEquals("non-generational ZGC",
                GenerationalZgcDefaultExample.classify(List.of("ZGC Cycles", "ZGC Pauses")));
    }

    /** Any other collector (G1 here, the default) is "not ZGC"; an empty list too. */
    @Test
    void otherCollectorsAreNotZgc() {
        assertEquals("not ZGC", GenerationalZgcDefaultExample.classify(List.of("G1 Young Generation")));
        assertEquals("not ZGC", GenerationalZgcDefaultExample.classify(List.of()));
    }

    /** The running JVM reports at least one collector, and the list is sorted for stable output. */
    @Test
    void collectorNamesAreSortedAndPresent() {
        List<String> names = GenerationalZgcDefaultExample.collectorNames();
        assertFalse(names.isEmpty());
        assertEquals(names.stream().sorted().toList(), names);
    }

    /** The teaching table covers the three flag combinations. */
    @Test
    void modeTableHasThreeRows() {
        assertEquals(3, GenerationalZgcDefaultExample.modeTable().size());
    }

    /** {@code main --probe} prints this JVM's collector names and how they classify. */
    @Test
    void probePrintsCollectorNamesAndMode() {
        PrintStream original = System.out;
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        System.setOut(new PrintStream(bytes, true, StandardCharsets.UTF_8));
        try {
            GenerationalZgcDefaultExample.main(new String[] {"--probe"});
        } finally {
            System.setOut(original);
        }
        List<String> names = GenerationalZgcDefaultExample.collectorNames();
        assertEquals(names + System.lineSeparator() + GenerationalZgcDefaultExample.classify(names)
                + System.lineSeparator(), bytes.toString(StandardCharsets.UTF_8));
    }
}
