// Unit tests for exponential_search.go in the exponentialsearch package.
//
// Author: Animesh Kumar Dubey

package exponentialsearch

import (
	"math/rand"
	"slices"
	"testing"
)

func TestTable(t *testing.T) {
	tests := []struct {
		name   string
		xs     []int
		target int
		want   int
	}{
		{"empty", nil, 1, -1},
		{"single hit", []int{1}, 1, 0},
		{"single miss", []int{1}, 0, -1},
		{"index zero", []int{3, 6, 9, 12}, 3, 0},
		{"index one", []int{3, 6, 9, 12}, 6, 1},
		{"last of power-of-two length", []int{1, 2, 3, 4, 5, 6, 7, 8}, 8, 7},
		{"last of 17", []int{0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16}, 16, 16},
		{"above range", []int{1, 2, 3}, 9, -1},
		{"duplicates straddle a doubling", []int{1, 5, 5, 5, 5, 5, 6}, 5, 1},
	}
	for _, tc := range tests {
		if got := ExponentialSearch(tc.xs, tc.target); got != tc.want {
			t.Errorf("%s: got %d, want %d", tc.name, got, tc.want)
		}
	}
}

func TestEveryPositionOfEveryLength(t *testing.T) {
	for n := 1; n <= 40; n++ {
		xs := make([]int, n)
		for i := range xs {
			xs[i] = 3 * i
		}
		for i := range xs {
			if got := ExponentialSearch(xs, 3*i); got != i {
				t.Fatalf("n=%d: found %d at %d, want %d", n, 3*i, got, i)
			}
			if got := ExponentialSearch(xs, 3*i+1); got != -1 {
				t.Fatalf("n=%d: absent %d found at %d", n, 3*i+1, got)
			}
		}
	}
}

func TestRandomAgainstLeftmostScan(t *testing.T) {
	rng := rand.New(rand.NewSource(6))
	for trial := 0; trial < 500; trial++ {
		xs := make([]int, rng.Intn(50))
		for i := range xs {
			xs[i] = rng.Intn(20)
		}
		slices.Sort(xs)
		target := rng.Intn(22) - 1
		if got, want := ExponentialSearch(xs, target), slices.Index(xs, target); got != want {
			t.Fatalf("ExponentialSearch(%v, %d) = %d, want %d", xs, target, got, want)
		}
	}
}
