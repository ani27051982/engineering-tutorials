// Unit tests for jump_search.go in the jumpsearch package.
//
// Author: Animesh Kumar Dubey

package jumpsearch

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
		{"empty", nil, 3, -1},
		{"single hit", []int{3}, 3, 0},
		{"single miss", []int{3}, 4, -1},
		{"first", []int{1, 3, 5, 7, 9}, 1, 0},
		{"last", []int{1, 3, 5, 7, 9}, 9, 4},
		{"below range", []int{1, 3, 5}, -10, -1},
		{"above range", []int{1, 3, 5}, 10, -1},
		{"missing middle", []int{1, 3, 5, 7}, 4, -1},
		{"duplicates across blocks", []int{1, 2, 2, 2, 2, 2, 2, 2, 9}, 2, 1},
		{"leftmost at a block boundary", []int{0, 1, 5, 5, 5, 5, 5, 5, 5}, 5, 2},
	}
	for _, tc := range tests {
		if got := JumpSearch(tc.xs, tc.target); got != tc.want {
			t.Errorf("%s: JumpSearch(%v, %d) = %d, want %d", tc.name, tc.xs, tc.target, got, tc.want)
		}
	}
}

func TestIsqrt(t *testing.T) {
	for n, want := range map[int]int{0: 0, 1: 1, 3: 1, 4: 2, 8: 2, 9: 3, 99: 9, 100: 10, 1 << 62: 1 << 31} {
		if got := isqrt(n); got != want {
			t.Errorf("isqrt(%d) = %d, want %d", n, got, want)
		}
	}
}

func TestRandomAgainstLeftmostScan(t *testing.T) {
	rng := rand.New(rand.NewSource(2))
	for trial := 0; trial < 500; trial++ {
		xs := make([]int, rng.Intn(40))
		for i := range xs {
			xs[i] = rng.Intn(15)
		}
		slices.Sort(xs)
		target := rng.Intn(17) - 1
		want := slices.Index(xs, target)
		if got := JumpSearch(xs, target); got != want {
			t.Fatalf("JumpSearch(%v, %d) = %d, want %d", xs, target, got, want)
		}
	}
}

func TestStrings(t *testing.T) {
	if got := JumpSearch([]string{"ant", "bee", "cat", "dog"}, "cat"); got != 2 {
		t.Fatalf("got %d", got)
	}
}
