// Koko eating bananas: binary search on the answer for the smallest eating
// speed that finishes every pile within h hours.
//
// Author: Animesh Kumar Dubey

package binarysearchonanswer

import "fmt"

// MinEatingSpeed solves "Koko eating bananas": the smallest integer speed
// k >= 1 (bananas per hour) such that eating every pile takes at most h
// hours, where a pile of p bananas takes ceil(p / k) hours (Koko finishes a
// pile before starting the next, even if the hour is not used up).
//
// Total hours only fall as k grows, so the predicate "k is fast enough" is
// monotone; the answer lies in [1, max(piles)] (at max(piles) every pile
// takes one hour). Binary search finds the first k where it holds.
// ceil(p / k) is computed in integers as (p-1)/k + 1, which equals the
// textbook (p + k - 1) / k for p >= 1 but cannot overflow even when p and k
// are both close to MaxInt. Floating point division can round wrongly for
// huge piles.
//
// Errors: ErrEmptyInput for no piles, ErrNonPositive for a pile <= 0,
// ErrNotEnoughHours when h < len(piles).
//
// Complexity: O(n log(max pile)) time, O(1) extra space.
func MinEatingSpeed(piles []int, h int) (int, error) {
	if len(piles) == 0 {
		return 0, fmt.Errorf("%w: no piles", ErrEmptyInput)
	}
	lo, hi := 1, 1
	for i, p := range piles {
		if p <= 0 {
			return 0, fmt.Errorf("%w: pile %d at index %d", ErrNonPositive, p, i)
		}
		hi = max(hi, p)
	}
	if h < len(piles) {
		return 0, fmt.Errorf("%w: %d hours for %d piles", ErrNotEnoughHours, h, len(piles))
	}
	// Invariant: hi is fast enough; every speed below lo is too slow.
	for lo < hi {
		mid := lo + (hi-lo)/2
		if hoursNeeded(piles, mid) <= h {
			hi = mid
		} else {
			lo = mid + 1
		}
	}
	return lo, nil
}

// hoursNeeded returns the hours needed at speed k >= 1.
func hoursNeeded(piles []int, k int) int {
	hours := 0
	for _, p := range piles {
		hours += (p-1)/k + 1 // ceil(p / k) for p >= 1, no floats, no overflow
	}
	return hours
}
