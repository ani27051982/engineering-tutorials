//go:build integration

// Integration tests: algorithms fibonacci variants.
//
// Author: Animesh Kumar Dubey

package integration

import (
	"testing"

	"tutorials/dsa/algorithms/dynamicprogramming/fibonacci"
)

// TestFibonacciVariantsAgreeEverywhere checks memoised and bottom-up
// Fibonacci against each other on every valid input.
func TestFibonacciVariantsAgreeEverywhere(t *testing.T) {
	for n := 0; n <= fibonacci.MaxFibonacci; n++ {
		a, err1 := fibonacci.FibonacciMemo(n)
		b, err2 := fibonacci.FibonacciBottomUp(n)
		if err1 != nil || err2 != nil || a != b {
			t.Fatalf("F(%d): memo %d (%v), bottom-up %d (%v)", n, a, err1, b, err2)
		}
	}
}
