package algorithms.stringmatching.kmp;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Knuth-Morris-Pratt string matching: the prefix function tells how far the pattern can shift
 * after a mismatch, so the text is never re-read. O(n + m) time.
 *
 * @author Animesh Kumar Dubey
 */
public final class KnuthMorrisPratt {

    private KnuthMorrisPratt() {
        // static helpers only
    }

    /**
     * The prefix function: {@code pi[i]} = length of the longest PROPER prefix of
     * {@code pattern[0..i]} that is also a suffix of it. {@code pi[0] = 0}.
     *
     * <p>Built incrementally: {@code k = pi[i-1]} is the current border. If
     * {@code pattern[i] == pattern[k]} the border grows by one; otherwise fall back to the next
     * shorter border {@code k = pi[k-1]} and try again, down to 0. Each step either grows
     * {@code k} by one or shrinks it, so the total work is O(m).
     *
     * @param pattern the pattern
     * @return the prefix function, empty for an empty pattern
     */
    public static int[] prefixFunction(String pattern) {
        int m = pattern.length();
        int[] pi = new int[m];
        int k = 0;
        for (int i = 1; i < m; i++) {
            while (k > 0 && pattern.charAt(i) != pattern.charAt(k)) {
                k = pi[k - 1];
            }
            if (pattern.charAt(i) == pattern.charAt(k)) {
                k++;
            }
            pi[i] = k;
        }
        return pi;
    }

    /**
     * Every start index (ascending) where {@code pattern} occurs in {@code text}, overlapping
     * matches included.
     *
     * <p>{@code k} = how many pattern characters currently match the text ending at {@code i}.
     * On a mismatch, fall back {@code k = pi[k-1]} (the longest border that can still be
     * extended) instead of restarting, so the text pointer never moves backwards. After a full
     * match report {@code i - m + 1} and set {@code k = pi[k-1]}, not 0, so overlapping matches
     * are found. O(n + m) time, O(m) space.
     *
     * @param text    the text to search
     * @param pattern the non-empty pattern
     * @return the match positions; empty if the pattern is longer than the text
     * @throws IllegalArgumentException if {@code pattern} is empty
     */
    public static List<Integer> kmpSearch(String text, String pattern) {
        if (pattern.isEmpty()) {
            throw new IllegalArgumentException("pattern must not be empty");
        }
        int[] pi = prefixFunction(pattern);
        int m = pattern.length();
        List<Integer> out = new ArrayList<>();
        int k = 0;
        for (int i = 0; i < text.length(); i++) {
            while (k > 0 && text.charAt(i) != pattern.charAt(k)) {
                k = pi[k - 1];
            }
            if (text.charAt(i) == pattern.charAt(k)) {
                k++;
            }
            if (k == m) {
                out.add(i - m + 1);
                k = pi[k - 1]; // keep the border: the next match may overlap this one
            }
        }
        return out;
    }

    /**
     * Demo of Knuth-Morris-Pratt: the prefix function of a pattern (how far to fall back after a
     * mismatch, so the text pointer never moves backwards) and the matches it finds, an edge
     * case and a caught error.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=algorithms.stringmatching.kmp.KnuthMorrisPratt}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Knuth-Morris-Pratt ==");
        // pi[i] = length of the longest proper prefix of pattern[0..i] that is also its suffix.
        System.out.println("prefixFunction(\"ababaca\") -> " + Arrays.toString(prefixFunction("ababaca")));
        System.out.println("prefixFunction(\"aabaaab\") -> " + Arrays.toString(prefixFunction("aabaaab")));
        System.out.println("kmpSearch(\"ababcabcabababd\", \"ababd\") -> " + kmpSearch("ababcabcabababd", "ababd"));
        System.out.println("kmpSearch(\"aaaaa\", \"aa\") -> " + kmpSearch("aaaaa", "aa") + " (overlapping)");
        // Edge cases: an empty pattern has an empty prefix function; a longer pattern never matches.
        System.out.println("prefixFunction(\"\") -> " + Arrays.toString(prefixFunction("")) + ", kmpSearch(\"ab\", \"abc\") -> " + kmpSearch("ab", "abc"));
        try {
            kmpSearch("abc", "");
        } catch (IllegalArgumentException e) {
            System.out.println("kmpSearch(\"abc\", \"\") -> error: " + e.getMessage());
        }
    }
}
