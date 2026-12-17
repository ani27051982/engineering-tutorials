// Unit tests for interpolation_search.go in the interpolationsearch package.
//
// Author: Animesh Kumar Dubey

package interpolationsearch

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
		{"single hit", []int{5}, 5, 0},
		{"single miss", []int{5}, 6, -1},
		{"uniform hit", []int{10, 20, 30, 40, 50}, 40, 3},
		{"uniform miss", []int{10, 20, 30, 40, 50}, 35, -1},
		{"below range", []int{10, 20}, 5, -1},
		{"above range", []int{10, 20}, 25, -1},
		{"all equal hit returns 0", []int{7, 7, 7, 7}, 7, 0},
		{"all equal miss", []int{7, 7, 7, 7}, 8, -1},
		{"leftmost of duplicates", []int{1, 2, 4, 4, 4, 4, 9}, 4, 2},
		{"skewed values", []int{1, 2, 4, 8, 16, 32, 64, 128, 1 << 40}, 64, 6},
		{"negatives", []int{-100, -50, -1, 0, 3}, -50, 1},
	}
	for _, tc := range tests {
		if got := InterpolationSearch(tc.xs, tc.target); got != tc.want {
			t.Errorf("%s: got %d, want %d", tc.name, got, tc.want)
		}
	}
}

func TestRandomAgainstLeftmostScan(t *testing.T) {
	rng := rand.New(rand.NewSource(4))
	for trial := 0; trial < 500; trial++ {
		xs := make([]int, rng.Intn(40))
		for i := range xs {
			xs[i] = rng.Intn(60) - 30
		}
		slices.Sort(xs)
		target := rng.Intn(64) - 32
		if got, want := InterpolationSearch(xs, target), slices.Index(xs, target); got != want {
			t.Fatalf("InterpolationSearch(%v, %d) = %d, want %d", xs, target, got, want)
		}
	}
}
