// Package groups is support code for the graph lessons that return a
// partition of the vertices (connected components, strongly connected
// components). It is not a lesson itself.
//
// Different traversals discover the same groups in different orders, and
// list the vertices inside a group in different orders. Normalise puts every
// answer in one canonical form so that all algorithms, and all six languages
// of the repo, can be compared with plain equality.
//
// Author: Animesh Kumar Dubey
package groups

import (
	"cmp"
	"slices"
)

// Normalise returns a canonical copy of groups: each group sorted ascending,
// then the groups sorted by their first (smallest) element. Empty groups are
// dropped. The result is never nil, so it encodes as [] when there are no
// groups (n = 0). The input is not modified.
//
// Because the groups of a partition are disjoint, ordering them by their
// smallest element is a total order.
//
// Complexity: O(V log V) time for V vertices in total, O(V) extra space.
func Normalise(groups [][]int) [][]int {
	out := make([][]int, 0, len(groups))
	for _, g := range groups {
		if len(g) == 0 {
			continue
		}
		sorted := slices.Clone(g)
		slices.Sort(sorted)
		out = append(out, sorted)
	}
	slices.SortFunc(out, func(a, b []int) int { return cmp.Compare(a[0], b[0]) })
	return out
}
