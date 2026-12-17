// Unit tests for inversions.go in the mergesort package.
//
// Author: Animesh Kumar Dubey

package mergesort

import (
	"math/rand"
	"slices"
	"testing"
)

// bruteInversions is the O(n^2) definition.
func bruteInversions(a []int) int {
	n := 0
	for i := range a {
		for j := i + 1; j < len(a); j++ {
			if a[i] > a[j] {
				n++
			}
		}
	}
	return n
}

func TestMergeSortCountInversions(t *testing.T) {
	cases := []struct {
		in     []int
		sorted []int
		inv    int
	}{
		{nil, []int{}, 0},
		{[]int{}, []int{}, 0},
		{[]int{1}, []int{1}, 0},
		{[]int{2, 4, 1, 3, 5}, []int{1, 2, 3, 4, 5}, 3},
		{[]int{5, 4, 3, 2, 1}, []int{1, 2, 3, 4, 5}, 10},
		{[]int{2, 2, 2, 2}, []int{2, 2, 2, 2}, 0}, // equal values are not inversions
		{[]int{3, 1, 3, 1}, []int{1, 1, 3, 3}, 3},
		{[]int{-1, -5, 0}, []int{-5, -1, 0}, 1},
	}
	for _, c := range cases {
		orig := slices.Clone(c.in)
		got := MergeSortCountInversions(c.in)
		if got.Sorted == nil || !slices.Equal(got.Sorted, c.sorted) || got.Inversions != c.inv {
			t.Errorf("MergeSortCountInversions(%v) = %+v, want %v %d", c.in, got, c.sorted, c.inv)
		}
		if !slices.Equal(orig, c.in) {
			t.Errorf("input %v was modified", orig)
		}
	}
}

func TestInversionsMatchBruteForce(t *testing.T) {
	rng := rand.New(rand.NewSource(11))
	for trial := 0; trial < 200; trial++ {
		a := make([]int, rng.Intn(40))
		for i := range a {
			a[i] = rng.Intn(10) - 5
		}
		got := MergeSortCountInversions(a)
		if got.Inversions != bruteInversions(a) || !slices.IsSorted(got.Sorted) {
			t.Fatalf("%v: got %+v, brute %d", a, got, bruteInversions(a))
		}
	}
}
