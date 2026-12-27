// Package fractionalknapsack solves the knapsack problem when items may be
// split, with the greedy "best value per unit of weight first" rule.
//
// Author: Animesh Kumar Dubey
package fractionalknapsack

import (
	"errors"
	"fmt"
	"math/bits"
	"sort"
)

// Sentinel errors, returned wrapped with details; test with errors.Is.
var (
	// ErrLengthMismatch is returned when weights and values differ in length.
	ErrLengthMismatch = errors.New("weights and values must have the same length")
	// ErrNegativeCapacity is returned for capacity < 0.
	ErrNegativeCapacity = errors.New("capacity must be non-negative")
	// ErrNonPositiveWeight is returned for a weight <= 0 (its ratio would be
	// undefined).
	ErrNonPositiveWeight = errors.New("weights must be positive")
	// ErrNegativeValue is returned for a value < 0.
	ErrNegativeValue = errors.New("values must be non-negative")
)

// FractionalKnapsack returns the largest total value that fits in capacity
// when any fraction of an item may be taken (item i is worth values[i] for
// weights[i] units of weight).
//
// Greedy: sort items by value/weight ratio, highest first, and take as much
// of each as still fits. Taking the densest item first is safe because
// swapping any unit of a less dense item for a unit of a denser one never
// lowers the total. (For the 0/1 knapsack this argument fails and DP is
// needed.)
//
// Ratios are compared by cross-multiplication, values[i]*weights[j] versus
// values[j]*weights[i], so the ORDER is exact integer arithmetic; the
// products are computed in 128 bits because two ints can multiply to more
// than 64. Ties keep the lower index (the total does not depend on it). Only the final
// contributions values[i]*take/weights[i] are floats.
//
// Empty input or capacity 0 gives 0. Complexity: O(n log n) time, O(n) space.
func FractionalKnapsack(weights, values []int, capacity int) (float64, error) {
	if len(weights) != len(values) {
		return 0, fmt.Errorf("%w: %d weights, %d values", ErrLengthMismatch, len(weights), len(values))
	}
	if capacity < 0 {
		return 0, fmt.Errorf("%w: %d", ErrNegativeCapacity, capacity)
	}
	for i := range weights {
		if weights[i] <= 0 {
			return 0, fmt.Errorf("%w: weights[%d] = %d", ErrNonPositiveWeight, i, weights[i])
		}
		if values[i] < 0 {
			return 0, fmt.Errorf("%w: values[%d] = %d", ErrNegativeValue, i, values[i])
		}
	}
	order := make([]int, len(weights))
	for i := range order {
		order[i] = i
	}
	sort.Slice(order, func(x, y int) bool {
		i, j := order[x], order[y]
		leftHi, leftLo := bits.Mul64(uint64(values[i]), uint64(weights[j]))
		rightHi, rightLo := bits.Mul64(uint64(values[j]), uint64(weights[i]))
		if leftHi != rightHi {
			return leftHi > rightHi // higher ratio first
		}
		if leftLo != rightLo {
			return leftLo > rightLo
		}
		return i < j
	})
	total, room := 0.0, capacity
	for _, i := range order {
		if room == 0 {
			break
		}
		take := min(weights[i], room)
		total += float64(values[i]) * float64(take) / float64(weights[i]) // float division
		room -= take
	}
	return total, nil
}
