package unit.algorithms.stringmatching.manacher;

import algorithms.stringmatching.manacher.Manacher;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Unit tests for {@link Manacher}.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("unit")
class ManacherTest {

    /** O(n^3) reference: leftmost longest palindrome. */
    private static String brute(String s) {
        String best = "";
        for (int i = 0; i < s.length(); i++) {
            for (int j = i + 1; j <= s.length(); j++) {
                String sub = s.substring(i, j);
                if (sub.length() > best.length() && new StringBuilder(sub).reverse().toString().equals(sub)) {
                    best = sub;
                }
            }
        }
        return best;
    }

    @Test
    void emptyAndSingle() {
        assertEquals("", Manacher.manacher(""));
        assertEquals("a", Manacher.manacher("a"));
    }

    @Test
    void oddAndEvenCentres() {
        assertEquals("bb", Manacher.manacher("cbbd"));
        assertEquals("geeksskeeg", Manacher.manacher("forgeeksskeegfor"));
        assertEquals("aaaa", Manacher.manacher("aaaa"));
    }

    @Test
    @DisplayName("ties keep the leftmost palindrome")
    void leftmostOnTies() {
        assertEquals("bab", Manacher.manacher("babad"));
        assertEquals("a", Manacher.manacher("abcde"));
        assertEquals("A", Manacher.manacher("Aa"));
    }

    @Test
    void agreesWithBruteForce() {
        Random random = new Random(17);
        for (int round = 0; round < 300; round++) {
            StringBuilder sb = new StringBuilder();
            int n = random.nextInt(14);
            for (int i = 0; i < n; i++) {
                sb.append((char) ('a' + random.nextInt(3)));
            }
            assertEquals(brute(sb.toString()), Manacher.manacher(sb.toString()), sb.toString());
        }
    }
}
