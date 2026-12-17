// Package timsort implements a simplified Timsort: natural runs, extended to
// a minimum length by binary insertion sort, merged under the run-stack
// invariants. No galloping mode (a speed optimisation that does not change the
// output).
//
// Like every sort in this repo it returns a NEW sorted slice and never
// modifies its input.
//
// Author: Animesh Kumar Dubey
package timsort

import "cmp"

// MinRun is the shortest run Timsort merges. Shorter natural runs are
// extended to MinRun elements (or to the end of the input) with binary
// insertion sort. CPython picks a value in 32..64 from n; it is fixed here so
// every language in the repo does the same steps.
const MinRun = 32

// TimSort sorts xs in ascending order. It is TimSortFunc with cmp.Compare.
//
// Complexity: O(n log n) time worst case, O(n) on already sorted (or reversed)
// input; O(n) extra space.
func TimSort[T cmp.Ordered](xs []T) []T {
	return TimSortFunc(xs, cmp.Compare[T])
}

// TimSortFunc sorts xs by compare (negative: a < b, zero: equal, positive:
// a > b, like slices.SortFunc). It is stable: elements that compare equal keep
// their input order.
//
// Steps:
//
//  1. From the current position, find a natural run: non-descending
//     (a[i] <= a[i+1]) or STRICTLY descending (a[i] > a[i+1]). A strictly
//     descending run is reversed in place. A run with equal neighbours is never
//     reversed, because reversing [5a, 5b] would swap equal keys.
//  2. If the run is shorter than min(MinRun, remaining), extend it to that
//     length with binary insertion sort, inserting at the UPPER bound (after
//     equal keys) so the extension is stable too.
//  3. Push (start, length) on a stack of pending runs and merge neighbours
//     while the invariants fail. With lengths ..., W, Z, Y, X (X on top):
//     if Z <= Y + X or W <= Z + Y, merge Y with the smaller of Z and X;
//     else if Y <= X, merge Y and X. Keeping run lengths growing like
//     Fibonacci numbers down the stack bounds its height by O(log n) and keeps
//     merges balanced. (The W check is the 2015 fix for a bug in the original
//     rule found by formal verification.)
//  4. At the end, merge what is left on the stack.
//
// Every merge takes from the LEFT run on ties, which with step 1 and 2 is what
// makes the whole sort stable.
//
// Complexity: O(n log n) time worst case, O(n) when the input is one run;
// O(n) extra space.
func TimSortFunc[T any](xs []T, compare func(a, b T) int) []T {
	s := &sorter[T]{a: make([]T, len(xs)), less: func(x, y T) bool { return compare(x, y) < 0 }}
	copy(s.a, xs) // s.a is never nil and never aliases the input
	n := len(s.a)
	for lo := 0; lo < n; {
		hi := s.naturalRunEnd(lo)
		if forced := min(lo+MinRun, n); hi < forced {
			s.binaryInsertion(lo, forced, hi)
			hi = forced
		}
		s.runs = append(s.runs, run{start: lo, length: hi - lo})
		s.mergeCollapse()
		lo = hi
	}
	s.mergeForceCollapse()
	return s.a
}

// run is a sorted slice a[start : start+length] waiting to be merged.
type run struct{ start, length int }

// sorter holds the working copy and the stack of pending runs.
type sorter[T any] struct {
	a    []T
	runs []run
	less func(x, y T) bool
}

// naturalRunEnd returns hi such that a[lo:hi] is a natural run, reversing it
// first if it was strictly descending.
func (s *sorter[T]) naturalRunEnd(lo int) int {
	a, n := s.a, len(s.a)
	hi := lo + 1
	if hi == n {
		return hi
	}
	if s.less(a[hi], a[lo]) { // strictly descending
		for hi+1 < n && s.less(a[hi+1], a[hi]) {
			hi++
		}
		for i, j := lo, hi; i < j; i, j = i+1, j-1 {
			a[i], a[j] = a[j], a[i]
		}
	} else { // non-descending: a[hi] >= a[hi-1]
		for hi+1 < n && !s.less(a[hi+1], a[hi]) {
			hi++
		}
	}
	return hi + 1
}

// binaryInsertion inserts a[start:hi] one by one into the sorted a[lo:start].
// The insertion point is the upper bound (first element strictly greater), so
// an element lands AFTER equal keys and stability is kept.
func (s *sorter[T]) binaryInsertion(lo, hi, start int) {
	a := s.a
	for i := start; i < hi; i++ {
		x := a[i]
		left, right := lo, i
		for left < right {
			mid := left + (right-left)/2
			if s.less(x, a[mid]) {
				right = mid
			} else {
				left = mid + 1
			}
		}
		copy(a[left+1:i+1], a[left:i]) // shift right by one (copy handles overlap)
		a[left] = x
	}
}

// mergeCollapse restores the run-stack invariants after a push.
func (s *sorter[T]) mergeCollapse() {
	for len(s.runs) > 1 {
		k := len(s.runs) - 2 // runs[k] is Y, runs[k+1] is X
		r := s.runs
		if (k > 0 && r[k-1].length <= r[k].length+r[k+1].length) ||
			(k > 1 && r[k-2].length <= r[k-1].length+r[k].length) {
			if r[k-1].length < r[k+1].length {
				k-- // Z is smaller than X: merge Z and Y instead
			}
			s.mergeAt(k)
		} else if r[k].length <= r[k+1].length {
			s.mergeAt(k)
		} else {
			return
		}
	}
}

// mergeForceCollapse merges every remaining run, always merging Y with its
// smaller neighbour.
func (s *sorter[T]) mergeForceCollapse() {
	for len(s.runs) > 1 {
		k := len(s.runs) - 2
		if k > 0 && s.runs[k-1].length < s.runs[k+1].length {
			k--
		}
		s.mergeAt(k)
	}
}

// mergeAt merges runs[i] with runs[i+1] (they are adjacent in a).
func (s *sorter[T]) mergeAt(i int) {
	left, right := s.runs[i], s.runs[i+1]
	a := s.a
	// Copy only the left run out; the merged output overwrites a from
	// left.start, and can never overtake the unread part of the right run.
	tmp := append([]T(nil), a[left.start:right.start]...)
	end := right.start + right.length
	li, ri, out := 0, right.start, left.start
	for li < len(tmp) && ri < end {
		if s.less(a[ri], tmp[li]) { // take right only if STRICTLY smaller
			a[out] = a[ri]
			ri++
		} else {
			a[out] = tmp[li]
			li++
		}
		out++
	}
	copy(a[out:], tmp[li:]) // leftovers of the right run are already in place
	s.runs[i] = run{start: left.start, length: left.length + right.length}
	s.runs = append(s.runs[:i+1], s.runs[i+2:]...)
}
