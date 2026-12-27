// Unit tests for fractional_knapsack.go in the fractionalknapsack package.
//
// Author: Animesh Kumar Dubey

package fractionalknapsack

import (
	"errors"
	"math"
	"testing"
)

func TestFractionalKnapsack(t *testing.T) {
	cases := []struct {
		name     string
		w, v     []int
		capacity int
		want     float64
	}{
		{"classic", []int{10, 20, 30}, []int{60, 100, 120}, 50, 240},
		{"empty", []int{}, []int{}, 10, 0},
		{"capacity zero", []int{1}, []int{5}, 0, 0},
		{"everything fits", []int{1, 2}, []int{3, 4}, 100, 7},
		{"thirds, no integer division", []int{3}, []int{10}, 1, 10.0 / 3},
		{"unsorted ratios", []int{5, 1, 3}, []int{10, 10, 9}, 4, 19}, // ratios 2, 10, 3: items 1 and 2
		{"zero value item", []int{2, 2}, []int{0, 4}, 3, 4},
	}
	for _, c := range cases {
		got, err := FractionalKnapsack(c.w, c.v, c.capacity)
		if err != nil || math.Abs(got-c.want) > 1e-9 {
			t.Errorf("%s: got %v, %v; want %v", c.name, got, err, c.want)
		}
	}
}

func TestFractionalKnapsackErrors(t *testing.T) {
	cases := []struct {
		w, v     []int
		capacity int
		want     error
	}{
		{[]int{1, 2}, []int{1}, 3, ErrLengthMismatch},
		{[]int{1}, []int{1}, -1, ErrNegativeCapacity},
		{[]int{0, 2}, []int{5, 5}, 3, ErrNonPositiveWeight},
		{[]int{-1}, []int{5}, 3, ErrNonPositiveWeight},
		{[]int{1}, []int{-1}, 1, ErrNegativeValue},
	}
	for _, c := range cases {
		if _, err := FractionalKnapsack(c.w, c.v, c.capacity); !errors.Is(err, c.want) {
			t.Errorf("FractionalKnapsack(%v, %v, %d) error = %v, want %v", c.w, c.v, c.capacity, err, c.want)
		}
	}
}

// 4e9 * 4e9 does not fit in 64 bits. A wrapped product put the item with half
// the ratio first and lost half of the value.
func TestFractionalKnapsackRatioProductsAbove64Bits(t *testing.T) {
	w := []int{4_000_000_000, 4_000_000_000}
	for _, v := range [][]int{{4_000_000_000, 2_000_000_000}, {2_000_000_000, 4_000_000_000}} {
		got, err := FractionalKnapsack(w, v, 4_000_000_000)
		if err != nil || got != 4e9 {
			t.Errorf("FractionalKnapsack(%v, %v) = %v, %v; want 4e9", w, v, got, err)
		}
	}
}
