// Package dynamicprogramming collects classic dynamic-programming (DP)
// problems.
//
// DP applies when a problem has
//   - overlapping subproblems: the same smaller question is asked many times;
//   - optimal substructure: the best answer is built from best answers to
//     smaller questions.
//
// There are two ways to exploit that, both shown with Fibonacci:
//   - top-down (memoisation): write the natural recursion and cache results;
//   - bottom-up (tabulation): fill a table from the smallest subproblem up,
//     with no recursion at all.
package dynamicprogramming

import (
	"errors"
	"fmt"
)

// MaxFibonacci is the largest n whose Fibonacci number fits in an int64:
// F(92) = 7540113804746346429, while F(93) overflows.
const MaxFibonacci = 92

// Sentinel errors returned (wrapped) by the functions below.
var (
	// ErrNegativeInput is returned when an input that must be >= 0 is not.
	ErrNegativeInput = errors.New("input must be non-negative")
	// ErrOverflow is returned by the Fibonacci functions for n > MaxFibonacci.
	ErrOverflow = errors.New("result does not fit in int64")
	// ErrLengthMismatch is returned by Knapsack when weights and values
	// have different lengths.
	ErrLengthMismatch = errors.New("weights and values must have the same length")
)

// checkFibonacciInput validates n for both Fibonacci variants.
func checkFibonacciInput(n int) error {
	if n < 0 {
		return fmt.Errorf("%w: n = %d", ErrNegativeInput, n)
	}
	if n > MaxFibonacci {
		return fmt.Errorf("%w: n = %d > %d", ErrOverflow, n, MaxFibonacci)
	}
	return nil
}

// FibonacciMemo returns F(n) (F(0) = 0, F(1) = 1) with top-down
// memoisation: the plain recursion F(n) = F(n-1) + F(n-2) takes O(phi^n)
// calls, but caching each F(k) the first time it is computed means every
// value is computed once.
//
// Complexity: O(n) time, O(n) space for the cache and the recursion stack.
func FibonacciMemo(n int) (int64, error) {
	if err := checkFibonacciInput(n); err != nil {
		return 0, err
	}
	memo := make(map[int]int64, n+1)
	var fib func(k int) int64
	fib = func(k int) int64 {
		if k < 2 {
			return int64(k)
		}
		if v, ok := memo[k]; ok {
			return v
		}
		v := fib(k-1) + fib(k-2)
		memo[k] = v
		return v
	}
	return fib(n), nil
}

// FibonacciBottomUp returns F(n) by tabulation. Each value depends only on
// the previous two, so the "table" shrinks to two variables.
//
// Complexity: O(n) time, O(1) space.
func FibonacciBottomUp(n int) (int64, error) {
	if err := checkFibonacciInput(n); err != nil {
		return 0, err
	}
	var prev, cur int64 = 0, 1 // F(0), F(1)
	for i := 0; i < n; i++ {
		prev, cur = cur, prev+cur
	}
	return prev, nil
}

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
	dp := make([]int, amount+1)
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

// LCS returns the length of the longest common subsequence of a and b,
// comparing Unicode code points (runes), not bytes.
//
// dp[i][j] is the LCS length of the first i runes of a and the first j runes
// of b. If the last runes match they extend the LCS by one; otherwise we drop
// the last rune of one string or the other and keep the better result.
//
// Complexity: O(len(a) * len(b)) time and space.
func LCS(a, b string) int {
	x, y := []rune(a), []rune(b)
	dp := make([][]int, len(x)+1)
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

// Knapsack solves the 0/1 knapsack problem: choose a subset of items, each
// used at most once, with total weight <= capacity and maximum total value.
//
// dp[c] is the best value with capacity c using the items seen so far. The
// inner loop runs capacity DOWNWARDS so dp[c-w] still refers to the previous
// item set; running it upwards would let one item be taken twice (that is the
// unbounded knapsack).
//
// Complexity: O(len(weights) * capacity) time, O(capacity) space.
func Knapsack(weights, values []int, capacity int) (int, error) {
	if len(weights) != len(values) {
		return 0, fmt.Errorf("%w: %d weights, %d values", ErrLengthMismatch, len(weights), len(values))
	}
	if capacity < 0 {
		return 0, fmt.Errorf("%w: capacity = %d", ErrNegativeInput, capacity)
	}
	dp := make([]int, capacity+1)
	for i, w := range weights {
		if w < 0 {
			return 0, fmt.Errorf("%w: weight[%d] = %d", ErrNegativeInput, i, w)
		}
		for c := capacity; c >= w; c-- {
			dp[c] = max(dp[c], dp[c-w]+values[i])
		}
	}
	return dp[capacity], nil
}
