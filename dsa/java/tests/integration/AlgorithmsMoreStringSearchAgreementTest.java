package integration;

import algorithms.stringmatching.kmp.KnuthMorrisPratt;
import algorithms.stringmatching.naive.NaiveSearch;
import algorithms.stringmatching.rabinkarp.RabinKarp;
import algorithms.stringmatching.zalgorithm.ZAlgorithm;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Naive search, KMP, Rabin-Karp and the Z-algorithm must report exactly the same positions on
 * seeded random texts. A small alphabet makes matches, overlaps and near-misses common; the
 * KMP prefix function and the Z-array are also cross-checked against their definitions.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("integration")
class AlgorithmsMoreStringSearchAgreementTest {

    private static String randomString(Random random, int length, String alphabet) {
        StringBuilder sb = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            sb.append(alphabet.charAt(random.nextInt(alphabet.length())));
        }
        return sb.toString();
    }

    @Test
    void allFourSearchesAgreeOnRandomStrings() {
        Random random = new Random(2024);
        for (String alphabet : List.of("ab", "abc", "a$b~ ")) {
            for (int round = 0; round < 400; round++) {
                String text = randomString(random, random.nextInt(60), alphabet);
                String pattern = randomString(random, 1 + random.nextInt(6), alphabet);
                List<Integer> expected = NaiveSearch.naiveSearch(text, pattern);
                String context = "text=" + text + " pattern=" + pattern;
                assertEquals(expected, KnuthMorrisPratt.kmpSearch(text, pattern), "kmp " + context);
                assertEquals(expected, RabinKarp.rabinKarpSearch(text, pattern), "rabin-karp " + context);
                assertEquals(expected, ZAlgorithm.zSearch(text, pattern), "z " + context);
            }
        }
    }

    @Test
    void searchesAgreeWithStringIndexOfOnLongText() {
        Random random = new Random(99);
        String text = randomString(random, 20_000, "ab");
        String pattern = "abba";
        List<Integer> byIndexOf = new ArrayList<>();
        for (int i = text.indexOf(pattern); i >= 0; i = text.indexOf(pattern, i + 1)) {
            byIndexOf.add(i);
        }
        assertEquals(byIndexOf, KnuthMorrisPratt.kmpSearch(text, pattern));
        assertEquals(byIndexOf, RabinKarp.rabinKarpSearch(text, pattern));
        assertEquals(byIndexOf, ZAlgorithm.zSearch(text, pattern));
    }

    @Test
    void prefixFunctionAndZArrayMatchTheirDefinitions() {
        Random random = new Random(5);
        for (int round = 0; round < 300; round++) {
            String s = randomString(random, random.nextInt(25), "ab");
            int[] pi = KnuthMorrisPratt.prefixFunction(s);
            int[] z = ZAlgorithm.zArray(s);
            for (int i = 0; i < s.length(); i++) {
                int border = 0;
                for (int len = i; len > 0; len--) { // longest proper border of s[0..i]
                    if (s.substring(0, len).equals(s.substring(i + 1 - len, i + 1))) {
                        border = len;
                        break;
                    }
                }
                assertEquals(border, pi[i], "pi " + s + " at " + i);
                int lcp = 0;
                while (i + lcp < s.length() && s.charAt(lcp) == s.charAt(i + lcp)) {
                    lcp++;
                }
                assertEquals(lcp, z[i], "z " + s + " at " + i);
            }
        }
    }
}
