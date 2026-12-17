// Package fibonacci computes Fibonacci numbers twice, to show the two styles
// of dynamic programming (DP):
//   - top-down (memoisation): write the natural recursion and cache results;
//   - bottom-up (tabulation): fill a table from the smallest subproblem up,
//     with no recursion at all.
//
// Fibonacci is the classic first DP example because the naive recursion asks
// for the same F(k) an exponential number of times (overlapping
// subproblems).
//
// Author: Animesh Kumar Dubey
package fibonacci

import (
	"errors"
	"fmt"
)

// MaxFibonacci is the largest n whose Fibonacci number fits in an int64:
// F(92) = 7540113804746346429, while F(93) overflows.
const MaxFibonacci = 92

// Sentinel errors, returned wrapped with details; test with errors.Is.
var (
	// ErrNegativeInput is returned for n < 0.
	ErrNegativeInput = errors.New("input must be non-negative")
	// ErrOverflow is returned for n > MaxFibonacci.
	ErrOverflow = errors.New("result does not fit in int64")
)

// checkInput validates n for both variants.
func checkInput(n int) error {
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
	if err := checkInput(n); err != nil {
		return 0, err
	}
	// A fresh cache per call: no shared state, so concurrent calls are safe.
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
	if err := checkInput(n); err != nil {
		return 0, err
	}
	var prev, cur int64 = 0, 1 // F(0), F(1)
	// Invariant after i iterations: prev = F(i), cur = F(i+1).
	for i := 0; i < n; i++ {
		prev, cur = cur, prev+cur
	}
	return prev, nil
}
