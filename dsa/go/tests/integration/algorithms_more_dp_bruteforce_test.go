//go:build integration

// Integration tests: algorithms more dp bruteforce.
//
// Author: Animesh Kumar Dubey

package integration

import (
	"math"
	"math/rand"
	"testing"

	"tutorials/dsa/algorithms/dynamicprogramming/editdistance"
	"tutorials/dsa/algorithms/dynamicprogramming/knapsack"
	"tutorials/dsa/algorithms/dynamicprogramming/longestincreasingsubsequence"
	"tutorials/dsa/algorithms/dynamicprogramming/matrixchainmultiplication"
	"tutorials/dsa/algorithms/greedy/fractionalknapsack"
)

// moreBruteLIS tries every subsequence (bit mask) and keeps the longest
// strictly increasing one.
func moreBruteLIS(nums []int) int {
	best := 0
	for mask := 0; mask < 1<<len(nums); mask++ {
		length, last, ok := 0, math.MinInt, true
		for i, x := range nums {
			if mask>>i&1 == 1 {
				if x <= last {
					ok = false
					break
				}
				last = x
				length++
			}
		}
		if ok {
			best = max(best, length)
		}
	}
	return best
}

// moreBruteEditDistance is the plain recursion over the three edits.
func moreBruteEditDistance(a, b string) int {
	switch {
	case a == "":
		return len(b)
	case b == "":
		return len(a)
	case a[0] == b[0]:
		return moreBruteEditDistance(a[1:], b[1:])
	}
	return 1 + min(moreBruteEditDistance(a[1:], b), moreBruteEditDistance(a, b[1:]), moreBruteEditDistance(a[1:], b[1:]))
}

// moreBruteMatrixChain tries every split recursively without memoisation.
func moreBruteMatrixChain(dims []int, i, j int) int {
	if i == j {
		return 0
	}
	best := math.MaxInt
	for k := i; k < j; k++ {
		best = min(best, moreBruteMatrixChain(dims, i, k)+moreBruteMatrixChain(dims, k+1, j)+dims[i-1]*dims[k]*dims[j])
	}
	return best
}

// LIS, edit distance and matrix chain agree with exponential brute force on
// small seeded inputs.
func TestMoreDynamicProgrammingAgreesWithBruteForce(t *testing.T) {
	rng := rand.New(rand.NewSource(42))
	for trial := 0; trial < 200; trial++ {
		nums := randomInts(int64(trial), rng.Intn(13), 8)
		if got, want := longestincreasingsubsequence.LISLength(nums), moreBruteLIS(nums); got != want {
			t.Fatalf("LISLength(%v) = %d, brute force %d", nums, got, want)
		}
		if got := len(longestincreasingsubsequence.LISSequence(nums)); got != moreBruteLIS(nums) {
			t.Fatalf("LISSequence(%v) has length %d, brute force %d", nums, got, moreBruteLIS(nums))
		}

		a, b := moreRandomString(rng, rng.Intn(7), "abc"), moreRandomString(rng, rng.Intn(7), "abc")
		if got, want := editdistance.EditDistance(a, b), moreBruteEditDistance(a, b); got != want {
			t.Fatalf("EditDistance(%q, %q) = %d, brute force %d", a, b, got, want)
		}

		dims := make([]int, 2+rng.Intn(6))
		for i := range dims {
			dims[i] = 1 + rng.Intn(9)
		}
		res, err := matrixchainmultiplication.MatrixChain(dims)
		if want := moreBruteMatrixChain(dims, 1, len(dims)-1); err != nil || res.Cost != want {
			t.Fatalf("MatrixChain(%v) = %d, %v; brute force %d", dims, res.Cost, err, want)
		}
	}
}

// Allowing fractions can only help: the fractional knapsack is never below
// the 0/1 knapsack DP, and never above it by more than the most valuable
// single item (only one item is ever split).
func TestMoreFractionalKnapsackBoundsTheZeroOneKnapsack(t *testing.T) {
	for seed := int64(1); seed <= 100; seed++ {
		n := int(seed%8) + 1
		weights, values := randomInts(seed, n, 10), randomInts(seed+1000, n, 50)
		for i := range weights {
			weights[i]++ // weights must be positive
		}
		capacity := int(seed % 25)
		frac, err := fractionalknapsack.FractionalKnapsack(weights, values, capacity)
		if err != nil {
			t.Fatal(err)
		}
		whole, err := knapsack.Knapsack(weights, values, capacity)
		if err != nil {
			t.Fatal(err)
		}
		maxValue := 0
		for _, v := range values {
			maxValue = max(maxValue, v)
		}
		if frac < float64(whole)-1e-9 || frac > float64(whole+maxValue)+1e-9 {
			t.Fatalf("seed %d: fractional %v, 0/1 %d, max item %d", seed, frac, whole, maxValue)
		}
	}
}
