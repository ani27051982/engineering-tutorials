// Unit tests for knapsack.go in the knapsack package.
//
// Author: Animesh Kumar Dubey

package knapsack

import (
	"errors"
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
