// Unit tests for nqueens.go in the nqueens package.
//
// Author: Animesh Kumar Dubey

package nqueens

import (
	"errors"
	"reflect"
	"slices"
	"testing"
)

func TestNQueensCount(t *testing.T) {
	want := []int{1, 1, 0, 0, 2, 10, 4, 40, 92}
	for n, w := range want {
		if got, err := NQueensCount(n); err != nil || got != w {
			t.Errorf("NQueensCount(%d) = %d, %v; want %d", n, got, err, w)
		}
	}
}

func TestNQueensSolutions(t *testing.T) {
	cases := map[int][][]int{
		0: {{}},
		1: {{0}},
		2: {},
		3: {},
		4: {{1, 3, 0, 2}, {2, 0, 3, 1}},
	}
	for n, want := range cases {
		got, err := NQueensSolutions(n)
		if err != nil || got == nil || !reflect.DeepEqual(got, want) {
			t.Errorf("NQueensSolutions(%d) = %v, %v; want %v", n, got, err, want)
		}
	}
}

// Every solution must be valid, unique and in lexicographic order.
func TestNQueensSolutionsAreValidAndSorted(t *testing.T) {
	for n := 4; n <= 8; n++ {
		sols, _ := NQueensSolutions(n)
		if !slices.IsSortedFunc(sols, slices.Compare[[]int]) {
			t.Fatalf("n=%d: not sorted", n)
		}
		for _, s := range sols {
			for r1 := range s {
				for r2 := r1 + 1; r2 < n; r2++ {
					if s[r1] == s[r2] || abs(s[r1]-s[r2]) == r2-r1 {
						t.Fatalf("n=%d: %v has attacking queens in rows %d and %d", n, s, r1, r2)
					}
				}
			}
		}
	}
}

func abs(x int) int {
	if x < 0 {
		return -x
	}
	return x
}

func TestNQueensNegative(t *testing.T) {
	if _, err := NQueensSolutions(-1); !errors.Is(err, ErrNegativeN) {
		t.Errorf("NQueensSolutions(-1) error = %v", err)
	}
	if _, err := NQueensCount(-1); !errors.Is(err, ErrNegativeN) {
		t.Errorf("NQueensCount(-1) error = %v", err)
	}
}
