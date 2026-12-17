package algorithms.stringmatching.zalgorithm;

import java.util.ArrayList;
import java.util.List;

/**
 * The Z-algorithm: for every position, the length of the longest substring starting there
 * that is also a prefix of the string. Gives O(n + m) pattern search. O(n) time.
 *
 * @author Animesh Kumar Dubey
 */
public final class ZAlgorithm {

    private ZAlgorithm() {
        // static helpers only
    }

    /**
     * The Z-array: {@code z[i]} = length of the longest common prefix of {@code s} and
     * {@code s.substring(i)}. By this definition {@code z[0] = s.length()}.
     *
     * <p>Keep the "Z-box" {@code [left, right)}: the rightmost window found so far that equals
     * a prefix of {@code s}. For {@code i} inside it, {@code s[i..right)} equals
     * {@code s[i-left..right-left)}, so {@code z[i]} is at least {@code min(right - i, z[i-left])}
     * without comparing anything; then extend by direct comparison. Every successful comparison
     * moves {@code right} forward, so the total work is O(n).
     *
     * @param s the string
     * @return the Z-array, empty for {@code ""}
     */
    public static int[] zArray(String s) {
        int n = s.length();
        int[] z = new int[n];
        if (n == 0) {
            return z;
        }
        z[0] = n;
        int left = 0;
        int right = 0;
        for (int i = 1; i < n; i++) {
            if (i < right) {
                z[i] = Math.min(right - i, z[i - left]);
            }
            while (i + z[i] < n && s.charAt(z[i]) == s.charAt(i + z[i])) {
                z[i]++;
            }
            if (i + z[i] > right) {
                left = i;
                right = i + z[i];
            }
        }
        return z;
    }

    /**
     * Every start index (ascending) where {@code pattern} occurs in {@code text}, overlapping
     * matches included.
     *
     * <p>Compute the Z-array of {@code pattern + text}: position {@code i >= m} starts a match
     * exactly when {@code z[i] >= m}. The usual separator character ({@code pattern + "$" +
     * text}) is left out on purpose because the text may contain any character; without it a
     * Z-value can run past {@code m}, which is harmless since only {@code >= m} is tested.
     * O(n + m) time and space.
     *
     * @param text    the text to search
     * @param pattern the non-empty pattern
     * @return the match positions; empty if the pattern is longer than the text
     * @throws IllegalArgumentException if {@code pattern} is empty
     */
    public static List<Integer> zSearch(String text, String pattern) {
        if (pattern.isEmpty()) {
            throw new IllegalArgumentException("pattern must not be empty");
        }
        int m = pattern.length();
        int[] z = zArray(pattern + text);
        List<Integer> out = new ArrayList<>();
        for (int i = m; i + m <= m + text.length(); i++) {
            if (z[i] >= m) {
                out.add(i - m);
            }
        }
        return out;
    }
}
