// Package editdistance computes the Levenshtein distance between two
// strings with dynamic programming.
//
// Author: Animesh Kumar Dubey
package editdistance

// EditDistance returns the minimum number of single-character insertions,
// deletions and substitutions (each costs 1) that turn a into b. Characters
// are compared byte by byte, so the comparison is case-sensitive and "A" vs
// "a" costs 1. Transpositions are not a single operation here.
//
// dp[i][j] is the distance between the first i bytes of a and the first j
// bytes of b:
//
//	dp[i][0] = i, dp[0][j] = j            (delete or insert everything)
//	dp[i][j] = min(dp[i-1][j] + 1,        (delete a[i-1])
//	               dp[i][j-1] + 1,        (insert b[j-1])
//	               dp[i-1][j-1] + cost)   (cost 0 if a[i-1] == b[j-1], else 1)
//
// Row i only reads row i-1, so two rows of len(b)+1 cells are enough.
//
// Complexity: O(len(a) * len(b)) time, O(len(b)) space.
func EditDistance(a, b string) int {
	prev := make([]int, len(b)+1)
	cur := make([]int, len(b)+1)
	for j := range prev {
		prev[j] = j // turning "" into b[:j] takes j insertions
	}
	for i := 1; i <= len(a); i++ {
		cur[0] = i // turning a[:i] into "" takes i deletions
		for j := 1; j <= len(b); j++ {
			cost := 1
			if a[i-1] == b[j-1] {
				cost = 0
			}
			cur[j] = min(prev[j]+1, cur[j-1]+1, prev[j-1]+cost)
		}
		prev, cur = cur, prev
	}
	return prev[len(b)]
}
