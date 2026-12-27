package unit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tutorials.java10.unmodifiablecopies.UnmodifiableCopiesExample;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@code List/Set/Map.copyOf} and {@code Collectors.toUnmodifiableList/Set/Map}:
 * snapshot semantics, immutability, null rejection, de-duplication, and the duplicate-key rule
 * of {@code toUnmodifiableMap}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class UnmodifiableCopiesTest {

    @Test
    void articleKeepsADefensiveCopy() {
        var tags = new ArrayList<>(List.of("a"));
        var article = new UnmodifiableCopiesExample.Article("t", tags);
        tags.add("b");
        assertEquals(List.of("a"), article.tags());
        assertThrows(UnsupportedOperationException.class, () -> article.tags().add("c"));
    }

    @Test
    void articleRejectsNullTags() {
        assertThrows(NullPointerException.class, () -> new UnmodifiableCopiesExample.Article("t", Arrays.asList("a", null)));
        assertThrows(NullPointerException.class, () -> new UnmodifiableCopiesExample.Article("t", null));
    }

    @Test
    void copyIsASnapshotViewIsNot() {
        assertEquals("after source.add: view=[a, b] copy=[a]", UnmodifiableCopiesExample.copyVersusView());
    }

    @Test
    void copyOfImmutableListReturnsSameInstance() {
        var immutable = List.of(1, 2, 3);
        assertSame(immutable, List.copyOf(immutable));
    }

    @Test
    void setCopyOfDeduplicatesQuietlyAndMapCopyOfDoesNot() {
        assertEquals(Set.of("x", "y"), Set.copyOf(Arrays.asList("x", "y", "x")));
        assertEquals("Set.copyOf[x, y, x] -> [x, y], Map.copyOf -> {one=1, two=2}", UnmodifiableCopiesExample.setAndMapCopies());
        var source = new HashMap<String, Integer>();
        source.put("k", null);
        assertThrows(NullPointerException.class, () -> Map.copyOf(source)); // null values rejected too
        // An IdentityHashMap may hold two equal keys: copyOf refuses them instead of dropping one.
        var twins = new IdentityHashMap<String, Integer>();
        twins.put(new String("k"), 1);
        twins.put(new String("k"), 2);
        assertThrows(IllegalArgumentException.class, () -> Map.copyOf(twins));
    }

    @Test
    void unmodifiableCollectors() {
        assertEquals("list=[GO, JAVA, C, RUST] set=[1, 2, 4] map={1=c, 2=go, 4=java+rust}",
                UnmodifiableCopiesExample.unmodifiableCollectors(List.of("go", "java", "c", "rust")));
        List<String> collected = Stream.of("a").collect(Collectors.toUnmodifiableList());
        assertThrows(UnsupportedOperationException.class, () -> collected.add("b"));
    }

    @Test
    void toUnmodifiableMapRejectsDuplicateKeysWithoutMergeFunction() {
        assertThrows(IllegalStateException.class,
                () -> Stream.of("aa", "bb").collect(Collectors.toUnmodifiableMap(String::length, w -> w)));
    }

    @Test
    void unmodifiableCollectorsRejectNullElements() {
        assertThrows(NullPointerException.class,
                () -> Stream.of("a", null).collect(Collectors.toUnmodifiableList()));
    }

    @Test
    void attemptReportsExceptionNames() {
        assertEquals("ok", UnmodifiableCopiesExample.attempt(() -> { }));
        assertEquals("UnsupportedOperationException", UnmodifiableCopiesExample.attempt(() -> List.copyOf(List.of()).add(1)));
    }
}
