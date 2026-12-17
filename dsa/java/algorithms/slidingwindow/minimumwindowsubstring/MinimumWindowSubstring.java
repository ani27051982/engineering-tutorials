package algorithms.slidingwindow.minimumwindowsubstring;

import java.util.HashMap;
import java.util.Map;

/**
 * Minimum window substring: the shortest substring of {@code s} that contains every character
 * of {@code t}, counted with multiplicity. Expand right, shrink left. O(|s| + |t|) time.
 *
 * @author Animesh Kumar Dubey
 */
public final class MinimumWindowSubstring {

    private MinimumWindowSubstring() {
        // static helpers only
    }

    /**
     * Shortest substring of {@code s} containing all characters of {@code t} with multiplicity
     * ({@code t = "aa"} needs two {@code 'a'}); the leftmost among the shortest.
     *
     * <p>{@code need[ch]} = how many more {@code ch} the window still needs (negative = surplus);
     * {@code missing} = the total still needed. Move {@code right} across {@code s}, taking each
     * character into the window; when {@code missing} reaches 0 the window is valid, so shrink
     * from the left as long as it stays valid, recording it whenever it is strictly shorter than
     * the best (strict keeps the leftmost). Each index enters and leaves once:
     * O(|s| + |t|) time, O(alphabet) space.
     *
     * @param s the text; case-sensitive
     * @param t the characters required
     * @return the minimum window, or {@code ""} if none exists or {@code t} is empty
     */
    public static String minimumWindowSubstring(String s, String t) {
        if (t.isEmpty()) {
            return "";
        }
        Map<Character, Integer> need = new HashMap<>();
        for (int i = 0; i < t.length(); i++) {
            need.merge(t.charAt(i), 1, Integer::sum);
        }
        int missing = t.length();
        int left = 0;
        int bestStart = -1;
        int bestLength = Integer.MAX_VALUE;
        for (int right = 0; right < s.length(); right++) {
            char in = s.charAt(right);
            if (need.getOrDefault(in, 0) > 0) {
                missing--; // this copy was still needed
            }
            need.merge(in, -1, Integer::sum);
            while (missing == 0) {
                if (right - left + 1 < bestLength) {
                    bestStart = left;
                    bestLength = right - left + 1;
                }
                char out = s.charAt(left++);
                int after = need.merge(out, 1, Integer::sum);
                if (after > 0) {
                    missing++; // removed a needed copy: the window is no longer valid
                }
            }
        }
        return bestStart < 0 ? "" : s.substring(bestStart, bestStart + bestLength);
    }

    /**
     * Demo of the minimum window substring: grow the window until it holds every needed
     * character (with multiplicity), then shrink it from the left while it stays valid. Shows a
     * repeated letter in the target, no solution, an edge case and a caught error.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=algorithms.slidingwindow.minimumwindowsubstring.MinimumWindowSubstring}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Minimum window substring ==");
        System.out.println("minimumWindowSubstring(\"ADOBECODEBANC\", \"ABC\") -> \"" + minimumWindowSubstring("ADOBECODEBANC", "ABC") + "\"");
        // "aa" needs two a's: the window must keep both.
        System.out.println("minimumWindowSubstring(\"baaca\", \"aa\") -> \"" + minimumWindowSubstring("baaca", "aa") + "\"");
        System.out.println("minimumWindowSubstring(\"abc\", \"d\") -> \"" + minimumWindowSubstring("abc", "d") + "\" (no window)");
        // Edge case: an empty target needs nothing, so the answer is empty.
        System.out.println("minimumWindowSubstring(\"abc\", \"\") -> \"" + minimumWindowSubstring("abc", "") + "\"");
        try {
            minimumWindowSubstring(null, "a");
        } catch (NullPointerException e) {
            System.out.println("minimumWindowSubstring(null, \"a\") -> error: NullPointerException (a string is required)");
        }
    }
}
