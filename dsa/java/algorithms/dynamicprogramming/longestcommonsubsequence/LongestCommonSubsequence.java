package algorithms.dynamicprogramming.longestcommonsubsequence;

/**
 * Longest common subsequence: the longest sequence of characters that appears, in order but not
 * necessarily adjacent, in both strings. O(|a| * |b|) time and space.
 *
 * @author Animesh Kumar Dubey
 */
public final class LongestCommonSubsequence {

    private LongestCommonSubsequence() {
        // static helpers only
    }

    /**
     * Length of the longest common subsequence. {@code dp[i][j]} = LCS of the first i chars of
     * a and the first j chars of b. O(|a| * |b|) time and space.
     *
     * @param a first string
     * @param b second string
     * @return the LCS length
     */
    public static int lcs(String a, String b) {
        int[][] dp = new int[a.length() + 1][b.length() + 1]; // row/column 0 = empty prefix
        for (int i = 1; i <= a.length(); i++) {
            for (int j = 1; j <= b.length(); j++) {
                dp[i][j] = a.charAt(i - 1) == b.charAt(j - 1)
                        ? dp[i - 1][j - 1] + 1
                        : Math.max(dp[i - 1][j], dp[i][j - 1]);
            }
        }
        return dp[a.length()][b.length()];
    }

    /**
     * Demo of the longest common subsequence: the classic DNA-like example, identical and
     * disjoint strings, an edge case and a caught error.
     *
     * <p>Run from {@code dsa/java}: {@code make run CLASS=algorithms.dynamicprogramming.longestcommonsubsequence.LongestCommonSubsequence}.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        System.out.println("== Longest common subsequence ==");
        // A subsequence keeps order but may skip characters: "GTAB" is in both strings.
        System.out.println("lcs(\"AGGTAB\", \"GXTXAYB\") -> " + lcs("AGGTAB", "GXTXAYB") + " (GTAB)");
        System.out.println("lcs(\"ABCBDAB\", \"BDCABA\") -> " + lcs("ABCBDAB", "BDCABA"));
        System.out.println("lcs(\"same\", \"same\") -> " + lcs("same", "same") + ", lcs(\"abc\", \"xyz\") -> " + lcs("abc", "xyz"));
        // Edge case: the empty string shares nothing with anything.
        System.out.println("lcs(\"\", \"abc\") -> " + lcs("", "abc"));
        try {
            lcs(null, "abc");
        } catch (NullPointerException e) {
            System.out.println("lcs(null, \"abc\") -> error: NullPointerException (a string is required)");
        }
    }
}
