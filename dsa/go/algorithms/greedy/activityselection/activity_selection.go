// Package activityselection picks the largest set of non-overlapping
// activities with the "earliest finish first" greedy rule.
//
// Author: Animesh Kumar Dubey
package activityselection

import (
	"errors"
	"fmt"
	"sort"
)

// ErrStartAfterFinish is returned (wrapped) for an activity whose start is
// later than its finish.
var ErrStartAfterFinish = errors.New("activity starts after it finishes")

// ActivitySelection returns a maximum-size set of mutually compatible
// activities as their ORIGINAL 0-based indices, in pick order (increasing
// finish time). Each activity is [start, finish] with start <= finish;
// zero-length and negative times are fine. Two activities are compatible
// when the later one starts at or after the earlier one finishes, so
// touching intervals such as [1, 3] and [3, 5] are both kept.
//
// Why earliest finish is safe (exchange argument): any optimal schedule can
// swap its first activity for the one that finishes first without creating
// an overlap, so taking the earliest finisher never loses.
//
// The indices are sorted by (finish, start, index), a total order, so the
// answer is the same in every language even with ties. The input is not
// modified; an empty input returns an empty, non-nil slice.
//
// Complexity: O(n log n) time for the sort, O(n) space.
func ActivitySelection(activities [][2]int) ([]int, error) {
	for i, a := range activities {
		if a[0] > a[1] {
			return nil, fmt.Errorf("%w: activity %d is %v", ErrStartAfterFinish, i, a)
		}
	}
	order := make([]int, len(activities))
	for i := range order {
		order[i] = i
	}
	sort.Slice(order, func(x, y int) bool {
		a, b := activities[order[x]], activities[order[y]]
		if a[1] != b[1] {
			return a[1] < b[1]
		}
		if a[0] != b[0] {
			return a[0] < b[0]
		}
		return order[x] < order[y]
	})
	chosen := []int{}
	lastFinish := 0
	for _, i := range order {
		if len(chosen) == 0 || activities[i][0] >= lastFinish { // >=: touching is allowed
			chosen = append(chosen, i)
			lastFinish = activities[i][1]
		}
	}
	return chosen, nil
}
