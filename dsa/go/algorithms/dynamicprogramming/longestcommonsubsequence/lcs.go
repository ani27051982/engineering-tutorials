// Package longestcommonsubsequence computes the length of the longest common
// subsequence (LCS) of two strings with dynamic programming.
//
// Author: Animesh Kumar Dubey
package longestcommonsubsequence

// LCS returns the length of the longest common subsequence of a and b,
// comparing Unicode code points (runes), not bytes. A subsequence keeps the
// order of characters but may skip some ("ace" is a subsequence of "abcde").
//
// dp[i][j] is the LCS length of the first i runes of a and the first j runes
// of b. If the last runes match they extend the LCS by one; otherwise we drop
// the last rune of one string or the other and keep the better result.
//
// Complexity: O(len(a) * len(b)) time and space.
func LCS(a, b string) int {
	x, y := []rune(a), []rune(b)
	dp := make([][]int, len(x)+1) // row 0 and column 0 stay 0: empty prefix
	for i := range dp {
		dp[i] = make([]int, len(y)+1)
	}
	for i := 1; i <= len(x); i++ {
		for j := 1; j <= len(y); j++ {
			if x[i-1] == y[j-1] {
				dp[i][j] = dp[i-1][j-1] + 1
			} else {
				dp[i][j] = max(dp[i-1][j], dp[i][j-1])
			}
		}
	}
	return dp[len(x)][len(y)]
}
