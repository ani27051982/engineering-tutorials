//go:build integration

package integration

import (
	"math/rand"
	"testing"

	dp "tutorials/dsa/algorithms/dynamicprogramming"
)

// bruteCoinChange tries every way to pay amount by deciding, for the first
// coin, how many copies to use, then recursing on the rest. Exponential, but
// obviously correct, which is the point of a cross-check.
func bruteCoinChange(coins []int, amount int) int {
	if amount == 0 {
		return 0
	}
	if len(coins) == 0 {
		return -1
	}
	best := -1
	for copies := 0; copies*coins[0] <= amount; copies++ {
		rest := bruteCoinChange(coins[1:], amount-copies*coins[0])
		if rest >= 0 && (best == -1 || copies+rest < best) {
			best = copies + rest
		}
	}
	return best
}

// bruteKnapsack enumerates all 2^n subsets with a bit mask.
func bruteKnapsack(weights, values []int, capacity int) int {
	best := 0
	for mask := 0; mask < 1<<len(weights); mask++ {
		w, v := 0, 0
		for i := range weights {
			if mask&(1<<i) != 0 {
				w += weights[i]
				v += values[i]
			}
		}
		if w <= capacity {
			best = max(best, v)
		}
	}
	return best
}

// TestCoinChangeMatchesBruteForce compares the DP with exhaustive search on
// small seeded random inputs.
func TestCoinChangeMatchesBruteForce(t *testing.T) {
	rng := rand.New(rand.NewSource(2024))
	for trial := 0; trial < 300; trial++ {
		coins := make([]int, 1+rng.Intn(4))
		for i := range coins {
			coins[i] = 1 + rng.Intn(9)
		}
		amount := rng.Intn(30)
		if got, want := dp.CoinChange(coins, amount), bruteCoinChange(coins, amount); got != want {
			t.Fatalf("CoinChange(%v, %d) = %d, brute force = %d", coins, amount, got, want)
		}
	}
}

// TestKnapsackMatchesBruteForce compares the DP with subset enumeration.
func TestKnapsackMatchesBruteForce(t *testing.T) {
	rng := rand.New(rand.NewSource(99))
	for trial := 0; trial < 300; trial++ {
		n := rng.Intn(9)
		weights, values := make([]int, n), make([]int, n)
		for i := 0; i < n; i++ {
			weights[i] = 1 + rng.Intn(10)
			values[i] = rng.Intn(50)
		}
		capacity := rng.Intn(25)
		got, err := dp.Knapsack(weights, values, capacity)
		if err != nil {
			t.Fatal(err)
		}
		if want := bruteKnapsack(weights, values, capacity); got != want {
			t.Fatalf("Knapsack(%v, %v, %d) = %d, brute force = %d", weights, values, capacity, got, want)
		}
	}
}

// TestFibonacciVariantsAgreeEverywhere checks memoised and bottom-up
// Fibonacci on every valid input.
func TestFibonacciVariantsAgreeEverywhere(t *testing.T) {
	for n := 0; n <= dp.MaxFibonacci; n++ {
		a, err1 := dp.FibonacciMemo(n)
		b, err2 := dp.FibonacciBottomUp(n)
		if err1 != nil || err2 != nil || a != b {
			t.Fatalf("F(%d): memo %d (%v), bottom-up %d (%v)", n, a, err1, b, err2)
		}
	}
}
