//go:build regression

// Regression tests: algorithms dynamicprogramming fixture.
//
// Author: Animesh Kumar Dubey

package regression

import (
	"fmt"
	"testing"

	"tutorials/dsa/algorithms/dynamicprogramming/coinchange"
	"tutorials/dsa/algorithms/dynamicprogramming/fibonacci"
	"tutorials/dsa/algorithms/dynamicprogramming/knapsack"
	"tutorials/dsa/algorithms/dynamicprogramming/longestcommonsubsequence"
)

// TestFixtureDynamicProgramming runs algorithms/dynamicprogramming.json, one
// section per algorithm folder.
func TestFixtureDynamicProgramming(t *testing.T) {
	var f struct {
		Fibonacci []struct {
			N        int   `json:"n"`
			Expected int64 `json:"expected"`
		} `json:"fibonacci"`
		CoinChange []struct {
			Coins    []int `json:"coins"`
			Amount   int   `json:"amount"`
			Expected int   `json:"expected"`
		} `json:"coin_change"`
		LCS []struct {
			A        string `json:"a"`
			B        string `json:"b"`
			Expected int    `json:"expected"`
		} `json:"lcs"`
		Knapsack []struct {
			Weights  []int `json:"weights"`
			Values   []int `json:"values"`
			Capacity int   `json:"capacity"`
			Expected int   `json:"expected"`
		} `json:"knapsack"`
	}
	// Decoding straight into int64 fields keeps fib(70) exact; decoding into
	// `any` would go through float64, which is exact only below 2^53.
	loadFixture(t, "algorithms/dynamicprogramming.json", &f)

	for _, c := range f.Fibonacci {
		t.Run(fmt.Sprintf("fibonacci/%d", c.N), func(t *testing.T) {
			memo, err := fibonacci.FibonacciMemo(c.N)
			if err != nil || memo != c.Expected {
				t.Errorf("FibonacciMemo = %d, %v; want %d", memo, err, c.Expected)
			}
			bottom, err := fibonacci.FibonacciBottomUp(c.N)
			if err != nil || bottom != c.Expected {
				t.Errorf("FibonacciBottomUp = %d, %v; want %d", bottom, err, c.Expected)
			}
		})
	}
	for _, c := range f.CoinChange {
		t.Run(fmt.Sprintf("coin_change/%v/%d", c.Coins, c.Amount), func(t *testing.T) {
			if got := coinchange.CoinChange(c.Coins, c.Amount); got != c.Expected {
				t.Errorf("CoinChange = %d, want %d", got, c.Expected)
			}
		})
	}
	for _, c := range f.LCS {
		t.Run(fmt.Sprintf("lcs/%q/%q", c.A, c.B), func(t *testing.T) {
			if got := longestcommonsubsequence.LCS(c.A, c.B); got != c.Expected {
				t.Errorf("LCS = %d, want %d", got, c.Expected)
			}
		})
	}
	for _, c := range f.Knapsack {
		t.Run(fmt.Sprintf("knapsack/%v/%d", c.Weights, c.Capacity), func(t *testing.T) {
			got, err := knapsack.Knapsack(c.Weights, c.Values, c.Capacity)
			if err != nil || got != c.Expected {
				t.Errorf("Knapsack = %d, %v; want %d", got, err, c.Expected)
			}
		})
	}
}
