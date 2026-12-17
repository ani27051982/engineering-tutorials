// Sentinel errors for the package plus ShipWithinDays, which binary searches
// the smallest ship capacity that delivers all packages in order within the
// given days.
//
// Author: Animesh Kumar Dubey

package binarysearchonanswer

import (
	"errors"
	"fmt"
)

// Sentinel errors for the shipping and eating-speed problems. They are
// wrapped with details; test with errors.Is.
var (
	// ErrEmptyInput is returned when there are no packages or no piles.
	ErrEmptyInput = errors.New("empty input")
	// ErrNonPositive is returned for a package weight or pile size <= 0, or
	// for fewer than one day.
	ErrNonPositive = errors.New("value must be positive")
	// ErrNotEnoughHours is returned by MinEatingSpeed when h < len(piles):
	// every pile takes at least one hour, so no speed is fast enough.
	ErrNotEnoughHours = errors.New("fewer hours than piles")
)

// ShipWithinDays returns the smallest ship capacity that delivers every
// package within days days. Packages ship IN ORDER; each day the ship loads a
// contiguous run of packages whose total weight is at most the capacity.
//
// The predicate "capacity c is enough" is monotone (if c works, c+1 works),
// and the answer lies in [max(weights), sum(weights)]: below the heaviest
// package nothing can carry it, and the total fits in one day. Binary search
// finds the first capacity in that range where the predicate is true.
// Checking one capacity is a greedy scan: keep loading until the next package
// would overflow, then start a new day.
//
// Errors: ErrEmptyInput for no weights, ErrNonPositive for a weight <= 0 or
// days < 1.
//
// Complexity: O(n log(sum(weights))) time, O(1) extra space.
func ShipWithinDays(weights []int, days int) (int, error) {
	if len(weights) == 0 {
		return 0, fmt.Errorf("%w: no packages", ErrEmptyInput)
	}
	if days < 1 {
		return 0, fmt.Errorf("%w: days = %d", ErrNonPositive, days)
	}
	lo, hi := 0, 0
	for i, w := range weights {
		if w <= 0 {
			return 0, fmt.Errorf("%w: weight %d at index %d", ErrNonPositive, w, i)
		}
		lo, hi = max(lo, w), hi+w
	}
	// Invariant: hi is feasible; every capacity below lo is not.
	for lo < hi {
		mid := lo + (hi-lo)/2
		if daysNeeded(weights, mid) <= days {
			hi = mid
		} else {
			lo = mid + 1
		}
	}
	return lo, nil
}

// daysNeeded is the greedy check: how many days does shipping take with this
// capacity? capacity must be >= the heaviest package.
func daysNeeded(weights []int, capacity int) int {
	days, load := 1, 0
	for _, w := range weights {
		if load+w > capacity {
			days, load = days+1, 0
		}
		load += w
	}
	return days
}
