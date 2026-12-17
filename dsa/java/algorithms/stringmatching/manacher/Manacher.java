package algorithms.stringmatching.manacher;

/**
 * Manacher's algorithm: the longest palindromic substring in linear time, by reusing the
 * mirror image of palindromes already found. O(n) time.
 *
 * @author Animesh Kumar Dubey
 */
public final class Manacher {

    private Manacher() {
        // static helpers only
    }

    /**
     * The longest palindromic substring of {@code s}; the leftmost one on ties.
     *
     * <ol>
     *   <li>Work on {@code t = "#a#b#...#"} (length {@code 2n + 1}), so even-length palindromes
     *       ({@code "bb"}) get a centre too (the {@code '#'} between the b's). The separator never
     *       needs to be compared against text characters because separators sit only at even
     *       positions of {@code t}.</li>
     *   <li>{@code p[i]} = radius of the longest palindrome centred at {@code t[i]}; that radius
     *       equals the palindrome's length in {@code s}, and it starts at
     *       {@code (i - p[i]) / 2} in {@code s}.</li>
     *   <li>Keep the palindrome reaching furthest right, {@code [center - p[center], right]}. For
     *       {@code i < right} the mirror {@code 2 * center - i} already knows its radius, so
     *       {@code p[i]} starts at {@code min(right - i, p[mirror])}; then expand directly. Each
     *       successful expansion moves {@code right}, so the total is O(n).</li>
     *   <li>Pick the largest radius; on equal length the smallest start.</li>
     * </ol>
     * O(n) time, O(n) space. Expanding around each of the 2n - 1 centres without the mirror trick
     * is the simpler O(n^2) alternative.
     *
     * @param s the text; case-sensitive
     * @return the longest palindromic substring, {@code ""} for {@code ""}
     */
    public static String manacher(String s) {
        if (s.isEmpty()) {
            return "";
        }
        int len = 2 * s.length() + 1;
        char[] t = new char[len];
        for (int i = 0; i < len; i++) {
            t[i] = (i % 2 == 0) ? '#' : s.charAt(i / 2);
        }
        int[] p = new int[len];
        int center = 0;
        int right = 0;
        for (int i = 0; i < len; i++) {
            if (i < right) {
                p[i] = Math.min(right - i, p[2 * center - i]);
            }
            while (i - p[i] - 1 >= 0 && i + p[i] + 1 < len && t[i - p[i] - 1] == t[i + p[i] + 1]) {
                p[i]++;
            }
            if (i + p[i] > right) {
                center = i;
                right = i + p[i];
            }
        }
        int bestLength = 0;
        int bestStart = 0;
        for (int i = 0; i < len; i++) {
            int start = (i - p[i]) / 2;
            if (p[i] > bestLength || (p[i] == bestLength && start < bestStart)) {
                bestLength = p[i];
                bestStart = start;
            }
        }
        return s.substring(bestStart, bestStart + bestLength);
    }

    /**
     * Demo of Manacher's algorithm: the longest palindromic substring in O(n), odd and even
     * lengths alike thanks to the {@code #} separators. Shows ties (leftmost wins), an edge case
     * and a caught error.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=algorithms.stringmatching.manacher.Manacher}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Manacher ==");
        System.out.println("manacher(\"babad\") -> \"" + manacher("babad") + "\" (\"aba\" is as long; the leftmost wins)");
        // "#a#b#b#a#": the even palindrome "abba" gets a centre on the '#' between the b's.
        System.out.println("manacher(\"cabbad\") -> \"" + manacher("cabbad") + "\" (even length)");
        System.out.println("manacher(\"forgeeksskeegfor\") -> \"" + manacher("forgeeksskeegfor") + "\"");
        System.out.println("manacher(\"abc\") -> \"" + manacher("abc") + "\" (single characters only)");
        // Edge case: the empty string.
        System.out.println("manacher(\"\") -> \"" + manacher("") + "\"");
        try {
            manacher(null);
        } catch (NullPointerException e) {
            System.out.println("manacher(null) -> error: NullPointerException (a string is required)");
        }
    }
}
