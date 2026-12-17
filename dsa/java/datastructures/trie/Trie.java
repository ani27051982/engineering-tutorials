package datastructures.trie;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * A trie (prefix tree) of strings: each edge is one character, so all words that share a prefix
 * share the path that spells it. Looking a word up costs O(L) for a word of length L, no matter
 * how many words are stored, and every prefix query is a walk to one node.
 *
 * <p>Each node has a map from character to child (not an array of 26 letters: any ASCII
 * character is allowed, uppercase included), an {@code isWord} flag ("a stored word ends here")
 * and a {@code count} of stored words in its subtree, which makes {@link #countPrefix} O(L).
 * Children are a {@link TreeMap}, so a depth-first walk visits words in character-code order:
 * {@link #autocomplete} comes out sorted for free ({@code "Band" < "b" < "ban"}).
 *
 * <p>Invariants: the root stands for the empty prefix and is never removed (the empty string is
 * a valid word, stored at the root); every non-root node lies on the path of at least one stored
 * word, i.e. {@code count > 0} (so {@link #nodeCount()} is always
 * {@code 1 + number of distinct non-empty prefixes of stored words}); {@code count} at the root
 * equals {@link #size()}.
 *
 * <p>Complexity (L = length of the word or prefix): insert, search, startsWith, countPrefix,
 * delete O(L * log 128) = O(L); autocomplete O(L + size of the subtree). Space O(total
 * characters) in the worst case, less when words share prefixes.
 *
 * @author Animesh Kumar Dubey
 */
public final class Trie {

    /** One node: the prefix spelled by the path from the root. */
    private static final class Node {
        final Map<Character, Node> children = new TreeMap<>();
        boolean isWord;
        int count; // stored words in this subtree, this node included
    }

    private final Node root = new Node();
    private int nodeCount = 1; // the root

    /** Creates an empty trie (just the root). */
    public Trie() {
    }

    /**
     * Adds {@code word}, creating the missing nodes along its path. O(L).
     *
     * @param word the word to store (may be empty)
     * @return {@code true} if it was new, {@code false} if already stored
     */
    public boolean insert(String word) {
        if (search(word)) {
            return false; // checked first so the counters are only bumped for a new word
        }
        Node n = root;
        n.count++;
        for (char c : word.toCharArray()) {
            Node child = n.children.get(c);
            if (child == null) {
                child = new Node();
                n.children.put(c, child);
                nodeCount++;
            }
            child.count++;
            n = child;
        }
        n.isWord = true;
        return true;
    }

    /**
     * Whether {@code word} itself is stored (not merely a prefix of a stored word). O(L).
     *
     * @param word the word
     * @return {@code true} if stored
     */
    public boolean search(String word) {
        Node n = walk(word);
        return n != null && n.isWord;
    }

    /**
     * Whether some stored word starts with {@code prefix}. Because every node lies on a stored
     * word's path, reaching the node is enough. An empty trie answers {@code false} even for
     * {@code ""}. O(L).
     *
     * @param prefix the prefix
     * @return {@code true} if at least one stored word has this prefix
     */
    public boolean startsWith(String prefix) {
        Node n = walk(prefix);
        return n != null && n.count > 0;
    }

    /**
     * Number of stored words that start with {@code prefix} ({@code ""} gives the size). O(L),
     * thanks to the per-node counter.
     *
     * @param prefix the prefix
     * @return how many stored words have this prefix
     */
    public int countPrefix(String prefix) {
        Node n = walk(prefix);
        return n == null ? 0 : n.count;
    }

    /**
     * Every stored word starting with {@code prefix} (including {@code prefix} itself if it is
     * stored), sorted by character code. O(L + size of the subtree).
     *
     * @param prefix the prefix
     * @return a new sorted list
     */
    public List<String> autocomplete(String prefix) {
        List<String> out = new ArrayList<>();
        Node n = walk(prefix);
        if (n != null) {
            collect(n, new StringBuilder(prefix), out);
        }
        return out;
    }

    /** Preorder walk: a word ends here before any longer word below it, then children in order. */
    private static void collect(Node n, StringBuilder path, List<String> out) {
        if (n.isWord) {
            out.add(path.toString());
        }
        for (Map.Entry<Character, Node> e : n.children.entrySet()) {
            path.append(e.getKey());
            collect(e.getValue(), path, out);
            path.deleteCharAt(path.length() - 1);
        }
    }

    /**
     * Removes {@code word} and PRUNES every node that no longer lies on a stored word's path, so
     * {@link #startsWith} stays truthful (after deleting "apply", "appl" is no longer a prefix of
     * anything). Nodes still used by another word, e.g. the "an" path when "ant" remains, are
     * kept. The root is never removed. O(L).
     *
     * @param word the word to remove
     * @return {@code true} if it was stored
     */
    public boolean delete(String word) {
        if (!search(word)) {
            return false;
        }
        Node n = root;
        n.count--;
        for (char c : word.toCharArray()) {
            Node child = n.children.get(c);
            child.count--;
            if (child.count == 0) {
                // Nothing stored below any more: drop the whole branch at once.
                nodeCount -= subtreeSize(child);
                n.children.remove(c);
                return true;
            }
            n = child;
        }
        n.isWord = false;
        return true;
    }

    private static int subtreeSize(Node n) {
        int total = 1;
        for (Node child : n.children.values()) {
            total += subtreeSize(child);
        }
        return total;
    }

    /**
     * Number of stored words. O(1).
     *
     * @return the size
     */
    public int size() {
        return root.count;
    }

    /**
     * Number of nodes including the root: always {@code 1 + number of distinct non-empty
     * prefixes of stored words}, which shows that pruning works. O(1).
     *
     * @return the node count
     */
    public int nodeCount() {
        return nodeCount;
    }

    /** The node spelled by {@code text}, or {@code null} if the path does not exist. */
    private Node walk(String text) {
        Node n = root;
        for (int i = 0; i < text.length() && n != null; i++) {
            n = n.children.get(text.charAt(i));
        }
        return n;
    }

    /**
     * Demo of the trie: inserting words that share prefixes, exact search versus prefix search,
     * prefix counts, autocomplete, delete with branch pruning, an edge case and a caught error.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=datastructures.trie.Trie}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Trie ==");
        Trie t = new Trie();
        for (String w : List.of("car", "cart", "cat", "dog")) {
            t.insert(w);
        }
        // "car", "cart" and "cat" share the nodes for "c" and "ca", so 4 words need only 9 nodes.
        System.out.println("insert car, cart, cat, dog -> size " + t.size() + ", nodeCount " + t.nodeCount());
        System.out.println("insert(\"car\") again -> " + t.insert("car"));
        System.out.println("search(\"car\") -> " + t.search("car") + ", search(\"ca\") -> " + t.search("ca") + " (a prefix, not a word)");
        System.out.println("startsWith(\"ca\") -> " + t.startsWith("ca") + ", startsWith(\"do\") -> " + t.startsWith("do") + ", startsWith(\"z\") -> " + t.startsWith("z"));
        System.out.println("countPrefix(\"car\") -> " + t.countPrefix("car"));
        System.out.println("autocomplete(\"ca\") -> " + t.autocomplete("ca"));
        // Deleting "cart" removes the node for 't' below "car": nothing else uses it.
        System.out.println("delete(\"cart\") -> " + t.delete("cart") + ", startsWith(\"cart\") -> " + t.startsWith("cart") + ", nodeCount " + t.nodeCount());
        System.out.println("delete(\"cow\") -> " + t.delete("cow") + " (never stored)");
        // Edge case: the empty prefix matches every word.
        System.out.println("autocomplete(\"\") -> " + t.autocomplete("") + ", countPrefix(\"\") -> " + t.countPrefix(""));
        try {
            t.insert(null);
        } catch (NullPointerException e) {
            System.out.println("insert(null) -> error: NullPointerException (a word must not be null)");
        }
    }
}
