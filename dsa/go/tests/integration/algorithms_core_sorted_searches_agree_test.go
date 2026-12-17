//go:build integration

// Integration tests: algorithms core sorted searches agree.
//
// Author: Animesh Kumar Dubey

package integration

import (
	"math/rand"
	"slices"
	"testing"

	"tutorials/dsa/algorithms/searching/binarysearch"
	"tutorials/dsa/algorithms/searching/exponentialsearch"
	"tutorials/dsa/algorithms/searching/interpolationsearch"
	"tutorials/dsa/algorithms/searching/jumpsearch"
	"tutorials/dsa/algorithms/searching/linearsearch"
	"tutorials/dsa/algorithms/searching/ternarysearch"
	"tutorials/dsa/algorithms/sorting/timsort"
)

// TestCoreSortedSearchesAgreeWithBinarySearch sorts seeded random data with
// Timsort and checks that jump, interpolation and exponential search return
// exactly what BinarySearch returns (the leftmost index or -1), and that this
// equals LinearSearch on the sorted data, for present and absent targets.
func TestCoreSortedSearchesAgreeWithBinarySearch(t *testing.T) {
	searches := map[string]func([]int, int) int{
		"JumpSearch":          jumpsearch.JumpSearch[int],
		"InterpolationSearch": interpolationsearch.InterpolationSearch,
		"ExponentialSearch":   exponentialsearch.ExponentialSearch[int],
		"LinearSearch":        linearsearch.LinearSearch[int],
	}
	rng := rand.New(rand.NewSource(31))
	for trial := 0; trial < 300; trial++ {
		raw := make([]int, rng.Intn(120))
		spread := 1 + rng.Intn(400)
		for i := range raw {
			raw[i] = rng.Intn(spread) - spread/2
		}
		xs := timsort.TimSort(raw)
		for probe := 0; probe < 10; probe++ {
			target := rng.Intn(spread+4) - spread/2 - 2
			want := binarysearch.BinarySearch(xs, target)
			for name, search := range searches {
				if got := search(xs, target); got != want {
					t.Fatalf("%s(%v, %d) = %d, BinarySearch = %d", name, xs, target, got, want)
				}
			}
		}
	}
}

// TestCoreTernarySearchFindsTheMaximum builds strictly unimodal slices from
// two sorted halves and checks the peak against slices.Max.
func TestCoreTernarySearchFindsTheMaximum(t *testing.T) {
	rng := rand.New(rand.NewSource(32))
	for trial := 0; trial < 200; trial++ {
		up, down := rng.Intn(40), rng.Intn(40)
		xs := make([]int, 0, up+down+1)
		v := 0
		for i := 0; i <= up; i++ { // strictly increasing up to the peak
			v += 1 + rng.Intn(5)
			xs = append(xs, v)
		}
		for i := 0; i < down; i++ { // strictly decreasing after it
			v -= 1 + rng.Intn(5)
			xs = append(xs, v)
		}
		got, err := ternarysearch.TernarySearch(xs)
		if err != nil || xs[got] != slices.Max(xs) {
			t.Fatalf("TernarySearch(%v) = %d, %v", xs, got, err)
		}
	}
}
