package algorithms.greedy.huffmancoding;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;

/**
 * Huffman coding: an optimal prefix-free binary code, built greedily by repeatedly merging the
 * two least frequent subtrees. O(n log n) time, O(n) space.
 *
 * <p>Ties are broken canonically so the codes are unique: every node has a creation number
 * (leaves 0..n-1 in input order, internal nodes n, n+1, ... as they are created) and the
 * priority queue orders by {@code (frequency, creation number)}.
 *
 * @author Animesh Kumar Dubey
 */
public final class HuffmanCoding {

    private HuffmanCoding() {
        // static helpers only
    }

    /**
     * One input symbol and how often it occurs.
     *
     * @param symbol    the symbol (unique within one input)
     * @param frequency how often it occurs, {@code > 0}
     */
    public record SymbolFrequency(String symbol, long frequency) {
    }

    /**
     * One symbol and its code.
     *
     * @param symbol the symbol
     * @param code   its code word, a non-empty string of {@code '0'} and {@code '1'}
     */
    public record SymbolCode(String symbol, String code) {
    }

    /** A tree node; {@code symbol} is null for internal nodes. */
    private record Node(long frequency, int creation, String symbol, Node left, Node right) {
    }

    /**
     * Builds the canonical Huffman code.
     *
     * <ol>
     *   <li>Push every symbol as a leaf (creation numbers 0..n-1 in input order).</li>
     *   <li>While more than one node is left: pop {@code x}, then {@code y} (the two smallest by
     *       {@code (frequency, creation)}); push a new node with frequency
     *       {@code x + y}, left child {@code x} (bit {@code '0'}) and right child {@code y}
     *       (bit {@code '1'}), and the next creation number.</li>
     *   <li>A symbol's code is the path from the root to its leaf.</li>
     * </ol>
     * Greedy-choice property: the two rarest symbols can always be siblings at the deepest
     * level of some optimal tree, so merging them first never hurts. A single symbol gets the
     * code {@code "0"} (an empty code could not be written to a stream). O(n log n) time.
     *
     * @param frequencies the symbols with their frequencies (not modified)
     * @return one entry per input symbol, in input order
     * @throws IllegalArgumentException if the input is empty, a frequency is {@code <= 0} or a
     *                                  symbol repeats
     */
    public static List<SymbolCode> huffmanCodes(List<SymbolFrequency> frequencies) {
        validate(frequencies);
        List<SymbolCode> out = new ArrayList<>();
        if (frequencies.size() == 1) {
            out.add(new SymbolCode(frequencies.get(0).symbol(), "0"));
            return out;
        }
        PriorityQueue<Node> queue = new PriorityQueue<>((a, b) -> a.frequency() != b.frequency()
                ? Long.compare(a.frequency(), b.frequency())
                : Integer.compare(a.creation(), b.creation()));
        int creation = 0;
        for (SymbolFrequency sf : frequencies) {
            queue.add(new Node(sf.frequency(), creation++, sf.symbol(), null, null));
        }
        while (queue.size() > 1) {
            Node x = queue.poll();
            Node y = queue.poll();
            queue.add(new Node(x.frequency() + y.frequency(), creation++, null, x, y));
        }
        Map<String, String> codes = new HashMap<>();
        assign(queue.poll(), new StringBuilder(), codes);
        for (SymbolFrequency sf : frequencies) {
            out.add(new SymbolCode(sf.symbol(), codes.get(sf.symbol())));
        }
        return out;
    }

    /**
     * Total length in bits of a message with these frequencies, encoded with
     * {@link #huffmanCodes}: the sum of {@code frequency * code length}. This is the smallest
     * possible for any prefix-free code. O(n log n) time.
     *
     * @param frequencies the symbols with their frequencies
     * @return the encoded length in bits
     * @throws IllegalArgumentException under the same conditions as {@link #huffmanCodes}
     */
    public static long huffmanTotalBits(List<SymbolFrequency> frequencies) {
        List<SymbolCode> codes = huffmanCodes(frequencies);
        long total = 0;
        for (int i = 0; i < codes.size(); i++) {
            total += frequencies.get(i).frequency() * codes.get(i).code().length();
        }
        return total;
    }

    private static void validate(List<SymbolFrequency> frequencies) {
        if (frequencies.isEmpty()) {
            throw new IllegalArgumentException("need at least one symbol");
        }
        Set<String> seen = new HashSet<>();
        for (SymbolFrequency sf : frequencies) {
            if (sf.frequency() <= 0) {
                throw new IllegalArgumentException("frequency must be > 0 for " + sf.symbol());
            }
            if (!seen.add(sf.symbol())) {
                throw new IllegalArgumentException("duplicate symbol " + sf.symbol());
            }
        }
    }

    /** Depth-first walk: left edges add '0', right edges add '1'. Depth is at most n - 1. */
    private static void assign(Node node, StringBuilder path, Map<String, String> codes) {
        if (node.symbol() != null) {
            codes.put(node.symbol(), path.toString());
            return;
        }
        path.append('0');
        assign(node.left(), path, codes);
        path.setLength(path.length() - 1);
        path.append('1');
        assign(node.right(), path, codes);
        path.setLength(path.length() - 1);
    }

    /**
     * Demo of Huffman coding: the prefix-free code for six symbols (rare symbols get longer
     * codes), the total encoded size compared with a fixed 3-bit code, a single symbol as edge
     * case and a caught error.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=algorithms.greedy.huffmancoding.HuffmanCoding}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Huffman coding ==");
        List<SymbolFrequency> freqs = List.of(
                new SymbolFrequency("a", 45), new SymbolFrequency("b", 13), new SymbolFrequency("c", 12),
                new SymbolFrequency("d", 16), new SymbolFrequency("e", 9), new SymbolFrequency("f", 5));
        // Repeatedly merge the two rarest nodes; the frequent "a" ends up one edge from the root.
        for (SymbolCode sc : huffmanCodes(freqs)) {
            System.out.println("  " + sc.symbol() + " -> " + sc.code());
        }
        long fixed = 3L * (45 + 13 + 12 + 16 + 9 + 5);
        System.out.println("huffmanTotalBits -> " + huffmanTotalBits(freqs) + " bits (a fixed 3-bit code needs " + fixed + ")");
        // Edge case: one symbol still needs one bit per occurrence.
        System.out.println("huffmanCodes([x: 7]) -> " + huffmanCodes(List.of(new SymbolFrequency("x", 7))).get(0).code() + ", total bits " + huffmanTotalBits(List.of(new SymbolFrequency("x", 7))));
        try {
            huffmanCodes(List.of());
        } catch (IllegalArgumentException e) {
            System.out.println("huffmanCodes([]) -> error: " + e.getMessage());
        }
    }
}
