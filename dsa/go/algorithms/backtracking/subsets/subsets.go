// Package subsets generates every subset of a slice by backtracking.
//
// Author: Animesh Kumar Dubey
package subsets

// Subsets returns all 2^n subsets of items in backtracking PRE-ORDER:
//
//	walk(start): emit a copy of cur;
//	             for i in start..n-1: push items[i]; walk(i+1); pop
//
// Each subset is emitted when it is first reached, not only at leaves, so
// [1, 2, 3] gives [] [1] [1 2] [1 2 3] [1 3] [2] [2 3] [3]. Elements keep
// their input order; duplicate values are not merged. [] -> [[]].
// items is not modified.
//
// Complexity: O(n * 2^n) time, O(n) extra space besides the output.
func Subsets(items []int) [][]int {
	out := make([][]int, 0, 1<<min(len(items), 20))
	cur := make([]int, 0, len(items))
	var walk func(start int)
	walk = func(start int) {
		out = append(out, append([]int{}, cur...)) // copy, cur is reused
		for i := start; i < len(items); i++ {
			cur = append(cur, items[i])
			walk(i + 1)
			cur = cur[:len(cur)-1]
		}
	}
	walk(0)
	return out
}
