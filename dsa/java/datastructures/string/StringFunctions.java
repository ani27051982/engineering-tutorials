package datastructures.string;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Classic string exercises as static functions: reverse the words, anagram check, run-length
 * encoding and decoding, and the longest common prefix. Each one is a pattern that comes back
 * often: tokenising by hand, counting with a table, run detection, and scanning in lock-step.
 *
 * <p>All functions are case-sensitive and treat every character (spaces and punctuation
 * included) as significant unless stated otherwise.
 *
 * @author Animesh Kumar Dubey
 */
public final class StringFunctions {

    private StringFunctions() {
    }

    /**
     * The words of {@code s} in reverse order, joined by single spaces. A word is a maximal run
     * of characters other than {@code ' '} (only the space counts as a separator), so leading,
     * trailing and repeated spaces disappear: {@code "  the sky  is "} gives
     * {@code "is sky the"}. Scanning by hand instead of {@code s.split(" ")} avoids the empty
     * strings that {@code split} produces between repeated spaces. O(n).
     *
     * @param s the text
     * @return the reversed sentence ({@code ""} if there are no words)
     */
    public static String reverseWords(String s) {
        List<String> words = new ArrayList<>();
        int i = 0;
        while (i < s.length()) {
            while (i < s.length() && s.charAt(i) == ' ') {
                i++; // skip a run of separators
            }
            int start = i;
            while (i < s.length() && s.charAt(i) != ' ') {
                i++;
            }
            if (i > start) {
                words.add(s.substring(start, i));
            }
        }
        Collections.reverse(words);
        return String.join(" ", words);
    }

    /**
     * Whether {@code a} and {@code b} contain the same characters with the same multiplicities.
     * Case-sensitive; spaces and punctuation count. One count table: +1 for every character of
     * {@code a}, -1 for every character of {@code b}; anagrams leave every count at 0. O(n)
     * expected, instead of the O(n log n) of sorting both strings.
     *
     * @param a first string
     * @param b second string
     * @return {@code true} if they are anagrams of each other
     */
    public static boolean isAnagram(String a, String b) {
        if (a.length() != b.length()) {
            return false; // cheap early exit
        }
        Map<Character, Integer> counts = new HashMap<>();
        for (int i = 0; i < a.length(); i++) {
            counts.merge(a.charAt(i), 1, Integer::sum);
            counts.merge(b.charAt(i), -1, Integer::sum);
        }
        for (int c : counts.values()) {
            if (c != 0) {
                return false;
            }
        }
        return true;
    }

    /**
     * Run-length encoding: every run of equal characters becomes its decimal count followed by
     * the character, counts of 1 included: {@code "aaabcc"} gives {@code "3a1b2c"}, twelve a's
     * give {@code "12a"}. Writing the 1s keeps decoding unambiguous. O(n).
     *
     * @param s the text; must not contain digits
     * @return the encoding ({@code ""} for {@code ""})
     * @throws IllegalArgumentException if {@code s} contains a digit (the decoder could not tell
     *                                  it from a count)
     */
    public static String rleEncode(String s) {
        StringBuilder out = new StringBuilder();
        int i = 0;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (isAsciiDigit(c)) {
                throw new IllegalArgumentException("cannot encode a digit: '" + c + "' at " + i);
            }
            int start = i;
            while (i < s.length() && s.charAt(i) == c) {
                i++;
            }
            out.append(i - start).append(c);
        }
        return out.toString();
    }

    /**
     * Decodes {@link #rleEncode} output. Grammar: {@code ([1-9][0-9]* non-digit)*}, so counts
     * may have several digits ({@code "12a"}), and adjacent runs of the same character are fine
     * ({@code "2a1a"} gives {@code "aaa"}). O(output length).
     *
     * @param s the encoding
     * @return the decoded text
     * @throws IllegalArgumentException on a missing count, a count of 0 or with a leading zero,
     *                                  trailing digits with no character, or a count too large
     */
    public static String rleDecode(String s) {
        StringBuilder out = new StringBuilder();
        int i = 0;
        while (i < s.length()) {
            char first = s.charAt(i);
            if (!isAsciiDigit(first)) {
                throw new IllegalArgumentException("missing count before '" + first + "' at " + i);
            }
            if (first == '0') {
                throw new IllegalArgumentException("count of 0 or with a leading zero at " + i);
            }
            int count = 0;
            while (i < s.length() && isAsciiDigit(s.charAt(i))) {
                try {
                    count = Math.addExact(Math.multiplyExact(count, 10), s.charAt(i) - '0');
                } catch (ArithmeticException e) {
                    throw new IllegalArgumentException("count too large at " + i, e);
                }
                i++;
            }
            if (i == s.length()) {
                throw new IllegalArgumentException("trailing count " + count + " has no character");
            }
            out.repeat(s.charAt(i), count);
            i++;
        }
        return out.toString();
    }

    private static boolean isAsciiDigit(char c) {
        return c >= '0' && c <= '9';
    }

    /**
     * The longest string that every element of {@code strings} starts with. Vertical scan:
     * compare column by column across all strings and stop at the first mismatch or at the end
     * of the shortest string. Case-sensitive. O(total characters examined), at most O(n * m).
     *
     * @param strings the strings
     * @return the common prefix ({@code ""} for an empty list)
     */
    public static String longestCommonPrefix(List<String> strings) {
        if (strings.isEmpty()) {
            return "";
        }
        String first = strings.get(0);
        for (int col = 0; col < first.length(); col++) {
            char c = first.charAt(col);
            for (String other : strings) {
                if (col == other.length() || other.charAt(col) != c) {
                    return first.substring(0, col);
                }
            }
        }
        return first;
    }
}
