// Unit tests for ternary_search.go in the ternarysearch package.
//
// Author: Animesh Kumar Dubey

package ternarysearch

import (
	"errors"
	"slices"
	"testing"
)

func TestTable(t *testing.T) {
	tests := []struct {
		name string
		xs   []int
		want int
	}{
		{"single", []int{4}, 0},
		{"two rising", []int{1, 2}, 1},
		{"two falling", []int{2, 1}, 0},
		{"three peak middle", []int{1, 3, 2}, 1},
		{"rise then fall", []int{1, 3, 5, 7, 6, 2}, 3},
		{"strictly increasing", []int{1, 2, 3, 4, 5, 6, 7}, 6},
		{"strictly decreasing", []int{7, 6, 5, 4, 3, 2, 1}, 0},
		{"negatives", []int{-9, -4, -1, -2, -8}, 2},
	}
	for _, tc := range tests {
		got, err := TernarySearch(tc.xs)
		if err != nil || got != tc.want {
			t.Errorf("%s: got (%d, %v), want %d", tc.name, got, err, tc.want)
		}
	}
}

func TestEveryPeakPositionOfEveryLength(t *testing.T) {
	for n := 1; n <= 30; n++ {
		for peak := 0; peak < n; peak++ {
			xs := make([]int, n)
			for i := range xs {
				xs[i] = -abs(i - peak) // strictly up to peak, strictly down after
			}
			if got, _ := TernarySearch(xs); got != peak {
				t.Fatalf("n=%d peak=%d: got %d (%v)", n, peak, got, xs)
			}
		}
	}
}

func TestEmptyIsAnError(t *testing.T) {
	if _, err := TernarySearch([]int{}); !errors.Is(err, ErrEmpty) {
		t.Fatalf("error = %v, want ErrEmpty", err)
	}
}

func TestPlateauBreaksThePrecondition(t *testing.T) {
	// Documented limitation: equal third-points away from the peak discard it.
	xs := []int{0, 0, 0, 0, 0, 0, 0, 9, 0}
	if got, _ := TernarySearch(xs); got != 0 {
		t.Fatalf("got %d, want the documented 0", got)
	}
	if slices.Max(xs) == xs[0] {
		t.Fatal("test input should have its maximum elsewhere")
	}
}

func abs(x int) int {
	if x < 0 {
		return -x
	}
	return x
}
