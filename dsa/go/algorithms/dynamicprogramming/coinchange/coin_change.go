// Package coinchange solves the minimum-coin change problem with dynamic
// programming.
//
// Author: Animesh Kumar Dubey
package coinchange

// CoinChange returns the minimum number of coins that sum to amount, using
// unlimited copies of each denomination, or -1 if amount cannot be made.
// Non-positive denominations are ignored. A negative amount returns -1.
//
// dp[x] is the fewest coins for amount x; dp[x] = 1 + min over coins c of
// dp[x-c]. amount+1 acts as "infinity" because no answer can need more than
// amount coins (that would require coins of value < 1).
//
// Complexity: O(amount * len(coins)) time, O(amount) space.
func CoinChange(coins []int, amount int) int {
	if amount < 0 {
		return -1
	}
	inf := amount + 1
	dp := make([]int, amount+1) // dp[0] = 0: zero coins make zero
	for x := 1; x <= amount; x++ {
		dp[x] = inf
		for _, c := range coins {
			if c > 0 && c <= x {
				dp[x] = min(dp[x], dp[x-c]+1)
			}
		}
	}
	if dp[amount] > amount {
		return -1
	}
	return dp[amount]
}
