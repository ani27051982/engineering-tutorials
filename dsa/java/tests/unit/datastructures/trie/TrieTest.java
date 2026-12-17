package unit.datastructures.trie;

import datastructures.trie.Trie;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit tests for {@link Trie}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class TrieTest {

    @Test
    void emptyTrie() {
        Trie t = new Trie();
        assertEquals(0, t.size());
        assertEquals(1, t.nodeCount());
        assertFalse(t.search(""));
        assertFalse(t.startsWith(""));
        assertEquals(0, t.countPrefix(""));
        assertEquals(List.of(), t.autocomplete(""));
        assertFalse(t.delete("a"));
    }

    @Test
    void insertSearchAndPrefixes() {
        Trie t = new Trie();
        assertTrue(t.insert("car"));
        assertTrue(t.insert("cart"));
        assertTrue(t.insert("cat"));
        assertFalse(t.insert("car"));
        assertEquals(3, t.size());
        assertTrue(t.search("car"));
        assertFalse(t.search("ca")); // a prefix, not a word
        assertTrue(t.startsWith("ca"));
        assertFalse(t.startsWith("cb"));
        assertEquals(2, t.countPrefix("car"));
        assertEquals(3, t.countPrefix(""));
        assertEquals(0, t.countPrefix("dog"));
        assertEquals(6, t.nodeCount()); // root, c, ca, car, cart, cat
    }

    @Test
    @DisplayName("autocomplete is sorted by character code, uppercase first")
    void autocompleteOrder() {
        Trie t = new Trie();
        for (String w : new String[] {"ban", "b", "Band", "band", "bandana"}) {
            t.insert(w);
        }
        assertEquals(List.of("Band", "b", "ban", "band", "bandana"), t.autocomplete(""));
        assertEquals(List.of("band", "bandana"), t.autocomplete("band"));
        assertEquals(List.of(), t.autocomplete("x"));
    }

    @Test
    void deletePrunes() {
        Trie t = new Trie();
        t.insert("to");
        t.insert("tea");
        t.insert("ten");
        assertTrue(t.delete("tea"));
        assertFalse(t.delete("tea"));
        assertFalse(t.delete("te")); // never stored
        assertEquals(List.of("ten", "to"), t.autocomplete("t"));
        assertEquals(5, t.nodeCount()); // root, t, to, te, ten
        t.delete("ten");
        t.delete("to");
        assertEquals(1, t.nodeCount());
        assertEquals(0, t.size());
    }

    @Test
    @DisplayName("node count is always 1 + distinct non-empty prefixes, under random churn")
    void nodeCountInvariant() {
        Random random = new Random(8);
        Trie t = new Trie();
        Set<String> model = new HashSet<>();
        for (int step = 0; step < 3000; step++) {
            StringBuilder w = new StringBuilder();
            for (int len = random.nextInt(5); len > 0; len--) {
                w.append((char) ('a' + random.nextInt(3)));
            }
            String word = w.toString();
            if (random.nextBoolean()) {
                assertEquals(model.add(word), t.insert(word));
            } else {
                assertEquals(model.remove(word), t.delete(word));
            }
            Set<String> prefixes = new HashSet<>();
            for (String s : model) {
                for (int i = 1; i <= s.length(); i++) {
                    prefixes.add(s.substring(0, i));
                }
            }
            assertEquals(1 + prefixes.size(), t.nodeCount());
        }
        assertEquals(List.copyOf(new TreeSet<>(model)), t.autocomplete(""));
    }
}
