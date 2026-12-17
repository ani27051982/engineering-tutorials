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
}
