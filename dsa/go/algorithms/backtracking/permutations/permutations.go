// Package permutations generates every ordering of a slice by backtracking
// over unused positions.
//
// Author: Animesh Kumar Dubey
package permutations

// Permutations returns all len(items)! arrangements of items.
//
// At every depth the next element is chosen among the UNUSED positions in
// increasing index order (a used[] array marks taken positions). The output
// is therefore in lexicographic order of the index sequences, which is plain
// lexicographic order when items is sorted and distinct; [3, 1, 2] starts
// [3 1 2], [3 2 1], [1 3 2]. Equal values are NOT merged: [1, 1, 2] gives 6
// lists. An empty input has one permutation, the empty one: [[]].
// items is not modified.
//
// Complexity: O(n * n!) time (n! leaves, each copied in O(n)), O(n) extra
// space besides the output.
func Permutations(items []int) [][]int {
	out := [][]int{}
	used := make([]bool, len(items))
	cur := make([]int, 0, len(items))
	var walk func()
	walk = func() {
		if len(cur) == len(items) {
			out = append(out, append([]int{}, cur...)) // copy, cur is reused
			return
		}
		for i, x := range items {
			if used[i] {
				continue
			}
			used[i] = true
			cur = append(cur, x)
			walk()
			cur = cur[:len(cur)-1] // undo the choice
			used[i] = false
		}
	}
	walk()
	return out
}
