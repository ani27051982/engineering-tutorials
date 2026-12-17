package algorithms.slidingwindow.longestsubstringwithoutrepeats;

import java.util.HashMap;
import java.util.Map;

/**
 * Longest substring without repeating characters, with a variable-size window and a
 * last-seen index per character. O(n) time.
 *
 * @author Animesh Kumar Dubey
 */
public final class LongestSubstringWithoutRepeats {

    private LongestSubstringWithoutRepeats() {
        // static helpers only
    }

    /**
     * The longest substring of {@code s} whose characters are all distinct; the leftmost one
     * if several are equally long. Its length is {@code result.length()}.
     *
     * <p>Invariant: {@code s[start..i]} has no repeated character. For each new character
     * {@code ch} at {@code i}: if {@code ch} was last seen at an index {@code >= start} (inside
     * the window), move {@code start} just past it; an older occurrence is outside the window and
     * must not move {@code start} backwards ({@code "abba"}). Record the window only when it is
     * strictly longer than the best so far, which keeps the leftmost on ties. Each index enters
     * and leaves the window once: O(n) time, O(alphabet) space for the map.
     *
     * @param s the text; case-sensitive
     * @return the longest repeat-free substring, {@code ""} for {@code ""}
     */
    public static String longestSubstringWithoutRepeats(String s) {
        Map<Character, Integer> lastSeen = new HashMap<>();
        int start = 0;
        int bestStart = 0;
        int bestLength = 0;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            Integer last = lastSeen.get(ch);
            if (last != null && last >= start) {
                start = last + 1;
            }
            lastSeen.put(ch, i);
            if (i - start + 1 > bestLength) { // strictly longer: keep the leftmost on ties
                bestStart = start;
                bestLength = i - start + 1;
            }
        }
        return s.substring(bestStart, bestStart + bestLength);
    }

    /**
     * Demo of the variable-size sliding window: the longest substring with no repeated
     * character, including the {@code "abba"} trap where the window start must never move
     * backwards. Ends with an edge case and a caught error.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=algorithms.slidingwindow.longestsubstringwithoutrepeats.LongestSubstringWithoutRepeats}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Longest substring without repeats ==");
        for (String s : new String[] {"abcabcbb", "bbbbb", "pwwkew", "abba"}) {
            // On a repeat, jump the window start just past the previous copy of that character.
            System.out.println("longestSubstringWithoutRepeats(\"" + s + "\") -> \"" + longestSubstringWithoutRepeats(s) + "\"");
        }
        // Edge case: the empty string.
        System.out.println("longestSubstringWithoutRepeats(\"\") -> \"" + longestSubstringWithoutRepeats("") + "\"");
        try {
            longestSubstringWithoutRepeats(null);
        } catch (NullPointerException e) {
            System.out.println("longestSubstringWithoutRepeats(null) -> error: NullPointerException (a string is required)");
        }
    }
}
