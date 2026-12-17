package unit.algorithms.greedy.huffmancoding;

import algorithms.greedy.huffmancoding.HuffmanCoding;
import algorithms.greedy.huffmancoding.HuffmanCoding.SymbolCode;
import algorithms.greedy.huffmancoding.HuffmanCoding.SymbolFrequency;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Unit tests for {@link HuffmanCoding}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class HuffmanCodingTest {

    private static List<SymbolFrequency> freqs(Object... symbolThenFrequency) {
        List<SymbolFrequency> out = new ArrayList<>();
        for (int i = 0; i < symbolThenFrequency.length; i += 2) {
            out.add(new SymbolFrequency((String) symbolThenFrequency[i], ((Integer) symbolThenFrequency[i + 1]).longValue()));
        }
        return out;
    }

    private static void assertPrefixFree(List<SymbolCode> codes) {
        for (SymbolCode a : codes) {
            for (SymbolCode b : codes) {
                if (a != b) {
                    assertFalse(b.code().startsWith(a.code()), a + " is a prefix of " + b);
                }
            }
        }
    }

    @Test
    void clrsExample() {
        List<SymbolFrequency> f = freqs("a", 45, "b", 13, "c", 12, "d", 16, "e", 9, "f", 5);
        assertEquals(List.of(new SymbolCode("a", "0"), new SymbolCode("b", "101"), new SymbolCode("c", "100"),
                new SymbolCode("d", "111"), new SymbolCode("e", "1101"), new SymbolCode("f", "1100")),
                HuffmanCoding.huffmanCodes(f));
        assertEquals(224, HuffmanCoding.huffmanTotalBits(f));
    }

    @Test
    void singleAndTwoSymbols() {
        assertEquals(List.of(new SymbolCode("x", "0")), HuffmanCoding.huffmanCodes(freqs("x", 7)));
        assertEquals(7, HuffmanCoding.huffmanTotalBits(freqs("x", 7)));
        assertEquals(List.of(new SymbolCode("a", "0"), new SymbolCode("b", "1")), HuffmanCoding.huffmanCodes(freqs("a", 3, "b", 3)));
    }

    @Test
    @DisplayName("a leaf that ties with a merged node is popped first (smaller creation number)")
    void leafTiesWithMergedNode() {
        // a and b merge into ab(2), creation 3; c(2) has creation 2, so c is popped first -> left.
        assertEquals(List.of(new SymbolCode("a", "10"), new SymbolCode("b", "11"), new SymbolCode("c", "0")),
                HuffmanCoding.huffmanCodes(freqs("a", 1, "b", 1, "c", 2)));
    }

    @Test
    void outputKeepsInputOrder() {
        List<SymbolCode> codes = HuffmanCoding.huffmanCodes(freqs("z", 1, "y", 50, "x", 2));
        assertEquals(List.of("z", "y", "x"), codes.stream().map(SymbolCode::symbol).toList());
    }

    @Test
    void codesArePrefixFreeOnRandomInput() {
        Random random = new Random(3);
        for (int round = 0; round < 50; round++) {
            List<SymbolFrequency> f = new ArrayList<>();
            int n = 1 + random.nextInt(12);
            for (int i = 0; i < n; i++) {
                f.add(new SymbolFrequency("s" + i, 1 + random.nextInt(20)));
            }
            assertPrefixFree(HuffmanCoding.huffmanCodes(f));
        }
    }

    @Test
    void rejectsBadInput() {
        assertThrows(IllegalArgumentException.class, () -> HuffmanCoding.huffmanCodes(List.of()));
        assertThrows(IllegalArgumentException.class, () -> HuffmanCoding.huffmanCodes(freqs("a", 0, "b", 1)));
        assertThrows(IllegalArgumentException.class, () -> HuffmanCoding.huffmanCodes(freqs("a", 1, "a", 2)));
        assertThrows(IllegalArgumentException.class, () -> HuffmanCoding.huffmanTotalBits(freqs("a", -1)));
    }
}
