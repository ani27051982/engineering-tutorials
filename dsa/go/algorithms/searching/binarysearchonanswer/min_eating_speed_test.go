// Unit tests for min_eating_speed.go in the binarysearchonanswer package.
//
// Author: Animesh Kumar Dubey

package binarysearchonanswer

import (
	"errors"
	"testing"
)

func TestMinEatingSpeed(t *testing.T) {
	tests := []struct {
		piles []int
		h     int
		want  int
	}{
		{[]int{3, 6, 7, 11}, 8, 4},
		{[]int{30, 11, 23, 4, 20}, 5, 30},
		{[]int{30, 11, 23, 4, 20}, 6, 23},
		{[]int{1}, 1, 1},
		{[]int{5, 5}, 10, 1},
		{[]int{1_000_000_000}, 2, 500_000_000},
		{[]int{1<<62 + 1}, 2, 1<<61 + 1}, // ceil in integers stays exact
	}
	for _, tc := range tests {
		if got, err := MinEatingSpeed(tc.piles, tc.h); err != nil || got != tc.want {
			t.Errorf("MinEatingSpeed(%v, %d) = %d, %v; want %d", tc.piles, tc.h, got, err, tc.want)
		}
	}
}

func TestMinEatingSpeedErrors(t *testing.T) {
	if _, err := MinEatingSpeed(nil, 3); !errors.Is(err, ErrEmptyInput) {
		t.Errorf("empty: %v", err)
	}
	if _, err := MinEatingSpeed([]int{0}, 1); !errors.Is(err, ErrNonPositive) {
		t.Errorf("zero pile: %v", err)
	}
	if _, err := MinEatingSpeed([]int{3, 3}, 1); !errors.Is(err, ErrNotEnoughHours) {
		t.Errorf("too few hours: %v", err)
	}
}

func TestHoursNeededIsMonotone(t *testing.T) {
	piles := []int{7, 15, 1, 30}
	prev := hoursNeeded(piles, 1)
	for k := 2; k <= 31; k++ {
		h := hoursNeeded(piles, k)
		if h > prev {
			t.Fatalf("hours went up from %d to %d at k=%d", prev, h, k)
		}
		prev = h
	}
}
