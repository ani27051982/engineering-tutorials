// Unit tests for ship_within_days.go in the binarysearchonanswer package.
//
// Author: Animesh Kumar Dubey

package binarysearchonanswer

import (
	"errors"
	"math/rand"
	"testing"
)

func TestShipWithinDays(t *testing.T) {
	tests := []struct {
		weights []int
		days    int
		want    int
	}{
		{[]int{1, 2, 3, 4, 5, 6, 7, 8, 9, 10}, 5, 15},
		{[]int{3, 2, 2, 4, 1, 4}, 3, 6},
		{[]int{10}, 1, 10},
		{[]int{5, 5, 5}, 3, 5}, // never below the heaviest package
		{[]int{5, 5, 5}, 1, 15},
		{[]int{1, 2, 3}, 10, 3},
	}
	for _, tc := range tests {
		if got, err := ShipWithinDays(tc.weights, tc.days); err != nil || got != tc.want {
			t.Errorf("ShipWithinDays(%v, %d) = %d, %v; want %d", tc.weights, tc.days, got, err, tc.want)
		}
	}
}

func TestShipWithinDaysErrors(t *testing.T) {
	if _, err := ShipWithinDays(nil, 1); !errors.Is(err, ErrEmptyInput) {
		t.Errorf("empty: %v", err)
	}
	if _, err := ShipWithinDays([]int{1, 2}, 0); !errors.Is(err, ErrNonPositive) {
		t.Errorf("zero days: %v", err)
	}
	if _, err := ShipWithinDays([]int{0, 1}, 1); !errors.Is(err, ErrNonPositive) {
		t.Errorf("zero weight: %v", err)
	}
}

func TestShipWithinDaysAgainstLinearScan(t *testing.T) {
	// The binary search must find the same capacity as trying every capacity
	// upwards from the heaviest package.
	rng := rand.New(rand.NewSource(8))
	for trial := 0; trial < 200; trial++ {
		weights := make([]int, 1+rng.Intn(12))
		heaviest := 0
		for i := range weights {
			weights[i] = 1 + rng.Intn(20)
			heaviest = max(heaviest, weights[i])
		}
		days := 1 + rng.Intn(len(weights)+2)
		want := heaviest
		for daysNeeded(weights, want) > days {
			want++
		}
		if got, _ := ShipWithinDays(weights, days); got != want {
			t.Fatalf("ShipWithinDays(%v, %d) = %d, want %d", weights, days, got, want)
		}
	}
}
