package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tutorials.java9.collectionfactories.CollectionFactoriesExample;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@link CollectionFactoriesExample} (JEP 269): List.of / Set.of / Map.of /
 * Map.ofEntries build compact immutable collections that reject nulls and duplicate keys.
 *
 * <p>Each test pins one rule a reader must remember: immutability, null-hostility, duplicate
 * handling and the difference between an unmodifiable view and a truly immutable copy.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class CollectionFactoriesTest {

    @Test
    void constantsHoldTheExpectedEntries() {
        assertEquals(List.of("SAT", "SUN"), CollectionFactoriesExample.WEEKEND);
        assertEquals(3, CollectionFactoriesExample.SAFE_METHODS.size());
        assertEquals(Integer.valueOf(443), CollectionFactoriesExample.PORTS.get("https"));
        assertEquals("Not Found", CollectionFactoriesExample.STATUS.get(404));
    }

    @Test
    void factoriesAreImmutable() {
        assertThrows(UnsupportedOperationException.class, () -> CollectionFactoriesExample.WEEKEND.add("MON"));
        assertThrows(UnsupportedOperationException.class, () -> CollectionFactoriesExample.SAFE_METHODS.remove("GET"));
        assertThrows(UnsupportedOperationException.class, () -> CollectionFactoriesExample.PORTS.put("ftp", 21));
    }

    @Test
    void nullsAndDuplicateKeysAreRejectedAtCreation() {
        assertThrows(NullPointerException.class, () -> List.of("a", null));
        assertThrows(NullPointerException.class, () -> Map.of("k", null));
        assertThrows(IllegalArgumentException.class, () -> Set.of("x", "x"));
        assertThrows(IllegalArgumentException.class, () -> Map.of("k", 1, "k", 2));
    }

    @Test
    void attemptReportsTheExceptionName() {
        assertEquals("UnsupportedOperationException",
                CollectionFactoriesExample.attempt(() -> List.of(1).add(2)));
        assertEquals("allowed", CollectionFactoriesExample.attempt(() -> List.of("a", "a")));
    }

    @Test
    void rulesListEveryLessonLine() {
        List<String> rules = CollectionFactoriesExample.rules();
        assertTrue(rules.size() >= 8, rules.toString());
        assertTrue(rules.stream().anyMatch(r -> r.contains("NullPointerException")));
    }

    @Test
    void unmodifiableViewStillSeesBackingChanges() {
        assertEquals("unmodifiable view before=[x] after backing.add=[x, y]",
                CollectionFactoriesExample.viewVersusImmutable());
    }

    @Test
    void mapEntryIsImmutableToo() {
        Map.Entry<String, Integer> e = Map.entry("k", 1);
        assertThrows(UnsupportedOperationException.class, () -> e.setValue(2));
    }
}
