package algorithms.stringmatching.naive;

import java.util.ArrayList;
import java.util.List;

/**
 * Naive (brute-force) string matching: try every alignment of the pattern against the text.
 * O(n * m) time.
 *
 * @author Animesh Kumar Dubey
 */
public final class NaiveSearch {

    private NaiveSearch() {
        // static helpers only
    }

    /**
     * Every start index (0-based, ascending) where {@code pattern} occurs in {@code text},
     * overlapping matches included ({@code "aa"} in {@code "aaaaa"} is at 0, 1, 2, 3).
     *
     * <p>For each start {@code i} from 0 to {@code n - m} INCLUSIVE, compare character by
     * character and stop at the first mismatch. O(n * m) worst case (e.g. {@code "aaa...ab"} in
     * {@code "aaaa..."}), O(1) extra space besides the output; on ordinary text mismatches come
     * early and it is fast.
     *
     * @param text    the text to search
     * @param pattern the non-empty pattern
     * @return the match positions; empty if the pattern is longer than the text
     * @throws IllegalArgumentException if {@code pattern} is empty
     */
    public static List<Integer> naiveSearch(String text, String pattern) {
        if (pattern.isEmpty()) {
            throw new IllegalArgumentException("pattern must not be empty");
        }
        int n = text.length();
        int m = pattern.length();
        List<Integer> out = new ArrayList<>();
        for (int i = 0; i + m <= n; i++) { // i <= n - m: the last alignment counts too
            int j = 0;
            while (j < m && text.charAt(i + j) == pattern.charAt(j)) {
                j++;
            }
            if (j == m) {
                out.add(i);
            }
        }
        return out;
    }

    /**
     * Demo of naive string matching: try every alignment of the pattern and compare character
     * by character. Shows overlapping matches, a pattern longer than the text, an edge case and
     * a caught error.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=algorithms.stringmatching.naive.NaiveSearch}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Naive string search ==");
        System.out.println("naiveSearch(\"abracadabra\", \"abra\") -> " + naiveSearch("abracadabra", "abra"));
        // Every alignment is tried, so overlapping matches are all found.
        System.out.println("naiveSearch(\"aaaa\", \"aa\") -> " + naiveSearch("aaaa", "aa") + " (overlapping)");
        System.out.println("naiveSearch(\"abc\", \"abcd\") -> " + naiveSearch("abc", "abcd") + " (pattern longer than text)");
        // Edge case: the whole text.
        System.out.println("naiveSearch(\"hello\", \"hello\") -> " + naiveSearch("hello", "hello"));
        try {
            naiveSearch("abc", "");
        } catch (IllegalArgumentException e) {
            System.out.println("naiveSearch(\"abc\", \"\") -> error: " + e.getMessage());
        }
    }
}
