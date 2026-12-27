// Package knapsack solves the 0/1 knapsack problem with dynamic programming.
//
// Author: Animesh Kumar Dubey
package knapsack

import (
	"errors"
	"fmt"
	"math"
)

// Sentinel errors, returned wrapped with details; test with errors.Is.
var (
	// ErrNegativeInput is returned for a negative capacity or weight.
	ErrNegativeInput = errors.New("input must be non-negative")
	// ErrLengthMismatch is returned when weights and values have different
	// lengths.
	ErrLengthMismatch = errors.New("weights and values must have the same length")
	// ErrOverflow is returned when the best total does not fit in an int.
	ErrOverflow = errors.New("the total value does not fit in an int")
)

// Knapsack solves the 0/1 knapsack problem: choose a subset of items, each
// used at most once, with total weight <= capacity and maximum total value.
//
// dp[c] is the best value with capacity c using the items seen so far. The
// inner loop runs capacity DOWNWARDS so dp[c-w] still refers to the previous
// item set; running it upwards would let one item be taken twice (that is the
// unbounded knapsack).
//
// int is 64 bits wide on every 64-bit platform, so totals far above 2^31 are
// exact. A total above math.MaxInt returns ErrOverflow instead of wrapping.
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
			if values[i] > math.MaxInt-dp[c-w] { // dp is never negative
				return 0, fmt.Errorf("%w (value[%d] = %d)", ErrOverflow, i, values[i])
			}
			dp[c] = max(dp[c], dp[c-w]+values[i])
		}
	}
	return dp[capacity], nil
}
