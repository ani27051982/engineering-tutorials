package searching

import (
	"errors"
	"math"
	"testing"
)

func TestLinearSearch(t *testing.T) {
	xs := []int{4, 2, 7, 2}
	if LinearSearch(xs, 2) != 1 || LinearSearch(xs, 9) != -1 || LinearSearch([]int{}, 1) != -1 {
		t.Fatal("LinearSearch returned a wrong index")
	}
	if LinearSearch([]string{"a", "b"}, "b") != 1 {
		t.Fatal("LinearSearch on strings")
	}
}

func TestBinarySearchAndLowerBound(t *testing.T) {
	cases := []struct {
		name           string
		xs             []int
		target         int
		wantIndex      int
		wantLowerBound int
	}{
		{"empty", []int{}, 3, -1, 0},
		{"single hit", []int{3}, 3, 0, 0},
		{"single miss above", []int{3}, 4, -1, 1},
		{"first", []int{1, 3, 5, 7, 9}, 1, 0, 0},
		{"last", []int{1, 3, 5, 7, 9}, 9, 4, 4},
		{"missing middle", []int{1, 3, 5, 7, 9}, 6, -1, 3},
		{"below range", []int{1, 3, 5}, -10, -1, 0},
		{"above range", []int{1, 3, 5}, 10, -1, 3},
		{"leftmost duplicate", []int{1, 2, 2, 2, 3}, 2, 1, 1},
		{"all duplicates", []int{5, 5, 5, 5}, 5, 0, 0},
	}
	for _, c := range cases {
		if got := BinarySearch(c.xs, c.target); got != c.wantIndex {
			t.Errorf("%s: BinarySearch = %d, want %d", c.name, got, c.wantIndex)
		}
		if got := LowerBound(c.xs, c.target); got != c.wantLowerBound {
			t.Errorf("%s: LowerBound = %d, want %d", c.name, got, c.wantLowerBound)
		}
	}
}

func TestSearchRotated(t *testing.T) {
	xs := []int{4, 5, 6, 7, 0, 1, 2}
	for i, x := range xs {
		if got := SearchRotated(xs, x); got != i {
			t.Errorf("SearchRotated(%d) = %d, want %d", x, got, i)
		}
	}
	for _, missing := range []int{3, -1, 8} {
		if got := SearchRotated(xs, missing); got != -1 {
			t.Errorf("SearchRotated(%d) = %d, want -1", missing, got)
		}
	}
	if SearchRotated([]int{}, 1) != -1 || SearchRotated([]int{1, 2, 3}, 3) != 2 {
		t.Error("edge cases: empty or unrotated input")
	}
}

func TestIntSqrt(t *testing.T) {
	cases := map[int]int{0: 0, 1: 1, 2: 1, 3: 1, 4: 2, 15: 3, 16: 4, 17: 4, 1 << 40: 1 << 20}
	for n, want := range cases {
		if got, err := IntSqrt(n); err != nil || got != want {
			t.Errorf("IntSqrt(%d) = %d, %v; want %d", n, got, err, want)
		}
	}
	// Largest input: must not overflow while squaring mid.
	if got, _ := IntSqrt(math.MaxInt64); got != 3037000499 {
		t.Errorf("IntSqrt(MaxInt64) = %d", got)
	}
	if _, err := IntSqrt(-1); !errors.Is(err, ErrNegative) {
		t.Errorf("IntSqrt(-1) error = %v", err)
	}
}
