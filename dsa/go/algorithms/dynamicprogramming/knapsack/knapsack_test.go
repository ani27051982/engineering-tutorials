// Unit tests for knapsack.go in the knapsack package.
//
// Author: Animesh Kumar Dubey

package knapsack

import (
	"errors"
	"math"
	"testing"
)

func TestKnapsack(t *testing.T) {
	cases := []struct {
		weights, values []int
		capacity, want  int
	}{
		{[]int{1, 3, 4, 5}, []int{1, 4, 5, 7}, 7, 9},
		{[]int{10, 20, 30}, []int{60, 100, 120}, 50, 220},
		{[]int{5}, []int{10}, 4, 0},
		{[]int{}, []int{}, 10, 0},
		{[]int{2, 2, 2}, []int{3, 3, 3}, 6, 9},
		{[]int{3}, []int{5}, 9, 5}, // 0/1: the item cannot be taken three times
	}
	for _, c := range cases {
		got, err := Knapsack(c.weights, c.values, c.capacity)
		if err != nil || got != c.want {
			t.Errorf("Knapsack(%v, %v, %d) = %d, %v; want %d", c.weights, c.values, c.capacity, got, err, c.want)
		}
	}
}

func TestKnapsackErrors(t *testing.T) {
	if _, err := Knapsack([]int{1}, []int{}, 5); !errors.Is(err, ErrLengthMismatch) {
		t.Errorf("mismatch error = %v", err)
	}
	if _, err := Knapsack([]int{1}, []int{1}, -1); !errors.Is(err, ErrNegativeInput) {
		t.Errorf("negative capacity error = %v", err)
	}
	if _, err := Knapsack([]int{-1}, []int{1}, 3); !errors.Is(err, ErrNegativeInput) {
		t.Errorf("negative weight error = %v", err)
	}
}

// Values that each fit in 32 bits can add up to more; int is 64-bit here.
func TestKnapsackTotalAbove32Bits(t *testing.T) {
	got, err := Knapsack([]int{1, 1}, []int{2_000_000_000, 2_000_000_000}, 2)
	if err != nil || got != 4_000_000_000 {
		t.Errorf("total = %d, %v; want 4000000000", got, err)
	}
}

// A total that does not fit in an int is an error, never a wrapped number.
func TestKnapsackOverflow(t *testing.T) {
	if got, err := Knapsack([]int{1, 1}, []int{math.MaxInt, 1}, 2); !errors.Is(err, ErrOverflow) {
		t.Errorf("Knapsack = %d, %v; want ErrOverflow", got, err)
	}
	// Only one of the two items fits, so nothing overflows.
	if got, err := Knapsack([]int{1, 1}, []int{math.MaxInt, 1}, 1); err != nil || got != math.MaxInt {
		t.Errorf("Knapsack = %d, %v; want MaxInt", got, err)
	}
}
