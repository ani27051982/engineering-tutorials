package regression.algorithms;

import algorithms.stringmatching.kmp.KnuthMorrisPratt;
import algorithms.stringmatching.manacher.Manacher;
import algorithms.stringmatching.naive.NaiveSearch;
import algorithms.stringmatching.rabinkarp.RabinKarp;
import algorithms.stringmatching.zalgorithm.ZAlgorithm;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Named regressions for the string-matching lessons.
 *
 * @author Animesh Kumar Dubey
 */
@Tag("regression")
class StringMatchingNamedBugsTest {

    /** A loop bound of {@code i < n - m} missed the match that covers the whole text. */
    @Test
    void naiveFindsTheMatchAtTheLastPosition() {
        assertEquals(List.of(0), NaiveSearch.naiveSearch("same", "same"));
    }

    /** Resetting k to 0 after a match missed overlapping matches. */
    @Test
    void kmpFindsOverlappingMatches() {
        assertEquals(List.of(0, 3), KnuthMorrisPratt.kmpSearch("aabaabaaab", "aabaa"));
        assertEquals(List.of(0, 1, 2, 3), KnuthMorrisPratt.kmpSearch("aaaaa", "aa"));
    }

    /** The pi[0] = -1 textbook convention leaked into the prefix function. */
    @Test
    void prefixFunctionStartsAtZero() {
        assertEquals(0, KnuthMorrisPratt.prefixFunction("abab")[0]);
    }

    /** Reporting hash hits without verifying them returned [0, 6, 12]. */
    @Test
    void rabinKarpVerifiesHashHits() {
        assertEquals(List.of(6), RabinKarp.rabinKarpSearch("cavsowwxuuevcavsow", "wxuuev"));
    }

    /** A negative intermediate hash after the subtraction made later windows miss. */
    @Test
    void rabinKarpRollingHashStaysNonNegative() {
        assertEquals(List.of(9), RabinKarp.rabinKarpSearch("~~~~~~~~~ab", "ab"));
    }

    /** The z[0] = 0 convention differs from this contract, where z[0] = len(s). */
    @Test
    void zArrayStartsWithTheLength() {
        assertEquals(4, ZAlgorithm.zArray("abab")[0]);
    }

    /** A '$' separator that also occurs in the text produced false matches. */
    @Test
    void zSearchNeedsNoSeparator() {
        assertEquals(List.of(1), ZAlgorithm.zSearch("a$b", "$b"));
    }

    /** Only odd-length centres missed "bb". */
    @Test
    void manacherFindsEvenPalindromes() {
        assertEquals("bb", Manacher.manacher("cbbd"));
    }

    /** Picking the rightmost on ties returned "aba" instead of "bab". */
    @Test
    void manacherKeepsTheLeftmostOnTies() {
        assertEquals("bab", Manacher.manacher("babad"));
    }
}
