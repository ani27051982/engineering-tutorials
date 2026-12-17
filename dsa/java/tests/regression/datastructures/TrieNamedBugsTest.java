package regression.datastructures;

import datastructures.trie.Trie;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Named regression tests for {@link Trie}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class TrieNamedBugsTest {

    /** delete() that only cleared the end flag left "appl" reachable: startsWith lied. */
    @Test
    void trieDeletePrunesDeadBranches() {
        Trie t = new Trie();
        t.insert("app");
        t.insert("apply");
        assertTrue(t.delete("apply"));
        assertFalse(t.startsWith("appl"));
        assertTrue(t.startsWith("app"));
        assertEquals(4, t.nodeCount()); // root, a, ap, app
    }

    /** Pruning that removed the whole path of a deleted prefix word also lost the longer words. */
    @Test
    void trieDeletePrefixWordKeepsLongerWords() {
        Trie t = new Trie();
        t.insert("an");
        t.insert("ant");
        assertTrue(t.delete("an"));
        assertFalse(t.search("an"));
        assertTrue(t.search("ant"));
        assertEquals(List.of("ant"), t.autocomplete("a"));
        assertEquals(4, t.nodeCount());
    }

    /** The empty string is a word stored at the root; deleting it must not remove the root. */
    @Test
    void trieEmptyStringWord() {
        Trie t = new Trie();
        assertFalse(t.startsWith(""));
        assertTrue(t.insert(""));
        assertFalse(t.insert(""));
        assertTrue(t.search(""));
        assertEquals(1, t.nodeCount());
        t.insert("b");
        assertEquals(List.of("", "b"), t.autocomplete(""));
        assertTrue(t.delete(""));
        assertEquals(List.of("b"), t.autocomplete(""));
        assertEquals(2, t.nodeCount());
    }
}
